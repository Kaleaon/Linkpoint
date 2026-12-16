package app.linkpoint.viewer.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AlertDialogDefaults
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonColors
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonColors
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.MenuItemColors
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.contentColorFor
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import app.linkpoint.viewer.theme.LocalFocusRingShape
import app.linkpoint.viewer.theme.LocalGlassEffectsEnabled
import app.linkpoint.viewer.theme.LocalLinkpoint
import app.linkpoint.viewer.theme.LocalLinkpointLayout
import app.linkpoint.viewer.theme.LocalLinkpointLook
import app.linkpoint.viewer.theme.NavChrome
import app.linkpoint.viewer.theme.SurfaceTreatment
import app.linkpoint.viewer.theme.SyncDialogWindowSystemBars
import app.linkpoint.viewer.theme.linkpointFocusRingIndicator

/** Semantic visual emphasis variants for [ThemedButton]. */
enum class ThemedButtonVariant {
    PRIMARY,
    TONAL,
    OUTLINED,
    TEXT,
}

/**
 * Semantic look-driven button wrapper replacing raw Material 3 `Button`, `FilledTonalButton`,
 * `OutlinedButton`, and `TextButton` across screen files.
 *
 * Reads [LocalLinkpointLook] for shape, borders, and WCAG 2.2 AA verified colors, while
 * guaranteeing >= 48dp minimum touch target size and TalkBack `Role.Button` semantics.
 */
@Composable
fun ThemedButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    variant: ThemedButtonVariant = ThemedButtonVariant.PRIMARY,
    enabled: Boolean = true,
    shape: Shape? = null,
    colors: ButtonColors? = null,
    border: BorderStroke? = null,
    contentPadding: PaddingValues? = null,
    interactionSource: MutableInteractionSource? = null,
    playInteractionSound: Boolean = true,
    content: @Composable RowScope.() -> Unit,
) {
    val look = LocalLinkpointLook.current
    val resolvedContentPadding = contentPadding ?: look.densityTokens.buttonContentPadding
    val layout = LocalLinkpointLayout.current
    val lp = LocalLinkpoint.current
    val cs = MaterialTheme.colorScheme
    val glassEnabled = LocalGlassEffectsEnabled.current
    val performUiAudio = rememberUiAudioPerformer()
    val resolvedShape = shape ?: look.buttonShape
    val isRetroBevel = look.navChrome == NavChrome.WIN95_CLASSIC || look.navChrome == NavChrome.WINAMP_CLASSIC
    val applyRetroBevel = isRetroBevel && variant != ThemedButtonVariant.TEXT
    val resolvedInteractionSource = interactionSource ?: remember { MutableInteractionSource() }
    val isPressed = if (applyRetroBevel) {
        resolvedInteractionSource.collectIsPressedAsState().value
    } else {
        false
    }
    val highlightColor = if (lp.isLight) cs.surfaceContainerLowest else cs.onSurface
    val shadowColor = cs.scrim
    val applySurfaceTreatment = !applyRetroBevel && variant != ThemedButtonVariant.TEXT && enabled
    val treatmentModifier = if (!applySurfaceTreatment) {
        Modifier
    } else {
        when (look.surfaceTreatment) {
            SurfaceTreatment.BEVEL ->
                Modifier
                    .clip(resolvedShape)
                    .drawWithContent {
                        drawContent()
                        drawRect(
                            brush = Brush.verticalGradient(
                                colorStops = arrayOf(
                                    0.0f to highlightColor.copy(alpha = 0.14f),
                                    0.5f to Color.Transparent,
                                    1.0f to shadowColor.copy(alpha = 0.12f),
                                ),
                            ),
                        )
                        val edgePx = 1.dp.toPx()
                        drawRect(
                            color = highlightColor.copy(alpha = if (lp.isLight) 0.42f else 0.24f),
                            topLeft = Offset.Zero,
                            size = Size(size.width, edgePx),
                        )
                        drawRect(
                            color = shadowColor.copy(alpha = 0.28f),
                            topLeft = Offset(0f, size.height - edgePx),
                            size = Size(size.width, edgePx),
                        )
                    }

            SurfaceTreatment.GLOSS ->
                Modifier
                    .clip(resolvedShape)
                    .drawWithContent {
                        drawContent()
                        val sheenHeight = size.height * 0.48f
                        drawRect(
                            brush = Brush.verticalGradient(
                                colorStops = arrayOf(
                                    0.0f to highlightColor.copy(alpha = if (glassEnabled) 0.30f else 0.18f),
                                    0.85f to highlightColor.copy(alpha = if (glassEnabled) 0.08f else 0.04f),
                                    1.0f to Color.Transparent,
                                ),
                                startY = 0f,
                                endY = sheenHeight,
                            ),
                            topLeft = Offset.Zero,
                            size = Size(size.width, sheenHeight),
                        )
                        val edgePx = 1.dp.toPx()
                        drawRect(
                            color = highlightColor.copy(alpha = if (glassEnabled) 0.50f else 0.28f),
                            topLeft = Offset.Zero,
                            size = Size(size.width, edgePx),
                        )
                    }

            SurfaceTreatment.FROSTED -> if (glassEnabled && variant == ThemedButtonVariant.OUTLINED) {
                Modifier
                    .clip(resolvedShape)
                    .liquidGlassSurface(
                        tint = cs.surfaceContainerHigh.copy(alpha = 0.65f),
                        accent = cs.primary,
                        highlight = highlightColor,
                        cornerRadius = layout.cornerSmall.coerceAtLeast(10.dp),
                        isLight = lp.isLight,
                        refractionStrength = 0.65f,
                        glassEnabled = true,
                        borderColor = look.outlinedButtonBorder,
                    )
            } else if (glassEnabled) {
                Modifier
                    .clip(resolvedShape)
                    .drawWithContent {
                        drawContent()
                        val edgePx = 1.dp.toPx()
                        drawRect(
                            color = highlightColor.copy(alpha = 0.22f),
                            topLeft = Offset.Zero,
                            size = Size(size.width, edgePx),
                        )
                    }
            } else {
                Modifier
            }

            SurfaceTreatment.STANDARD -> Modifier
        }
    }
    val sizedModifier = modifier
        .minimumInteractiveComponentSize()
        .linkpointFocusRingIndicator(resolvedInteractionSource)
        .then(
            if (applyRetroBevel) {
                Modifier.bevel3DFrame(sunken = isPressed, doubleBevel = true)
            } else {
                treatmentModifier
            },
        )
    val wrappedOnClick = {
        if (playInteractionSound) {
            performUiAudio(UiInteractionSound.BUTTON_TAP)
        }
        onClick()
    }

    CompositionLocalProvider(LocalFocusRingShape provides resolvedShape) {
        when (variant) {
            ThemedButtonVariant.PRIMARY -> Button(
                onClick = wrappedOnClick,
                modifier = sizedModifier,
                enabled = enabled,
                shape = resolvedShape,
                colors = colors ?: ButtonDefaults.buttonColors(
                    containerColor = look.primaryButtonContainer,
                    contentColor = look.primaryButtonContent,
                ),
                border = border,
                contentPadding = resolvedContentPadding,
                interactionSource = resolvedInteractionSource,
                content = content,
            )

            ThemedButtonVariant.TONAL -> FilledTonalButton(
                onClick = wrappedOnClick,
                modifier = sizedModifier,
                enabled = enabled,
                shape = resolvedShape,
                colors = colors ?: ButtonDefaults.filledTonalButtonColors(
                    containerColor = look.tonalButtonContainer,
                    contentColor = look.tonalButtonContent,
                ),
                border = border,
                contentPadding = resolvedContentPadding,
                interactionSource = resolvedInteractionSource,
                content = content,
            )

            ThemedButtonVariant.OUTLINED -> OutlinedButton(
                onClick = wrappedOnClick,
                modifier = sizedModifier,
                enabled = enabled,
                shape = resolvedShape,
                colors = colors ?: ButtonDefaults.outlinedButtonColors(
                    contentColor = look.outlinedButtonContent,
                ),
                border = border ?: if (isRetroBevel) null else BorderStroke(look.controlBorderWidth, look.outlinedButtonBorder),
                contentPadding = resolvedContentPadding,
                interactionSource = resolvedInteractionSource,
                content = content,
            )

            ThemedButtonVariant.TEXT -> TextButton(
                onClick = wrappedOnClick,
                modifier = sizedModifier,
                enabled = enabled,
                shape = resolvedShape,
                colors = colors ?: ButtonDefaults.textButtonColors(
                    contentColor = look.textButtonContent,
                ),
                border = border,
                contentPadding = resolvedContentPadding,
                interactionSource = resolvedInteractionSource,
                content = content,
            )
        }
    }
}

/**
 * Semantic look-driven text field wrapper replacing raw Material 3 `OutlinedTextField` / `TextField`
 * across screen files. Applies [LocalLinkpointLook] input shape, surface container, and WCAG 2.2 AA
 * border and text colors.
 *
 * When [errorMessage] is non-blank, sets `isError`, attaches TalkBack `SemanticsProperties.Error`
 * via [Modifier.linkpointFieldError], and renders a polite live-region `supportingText` if the
 * caller did not provide custom [supportingText].
 *
 * When [accessibilityLabel] is non-blank, attaches `SemanticsProperties.ContentDescription` via
 * [Modifier.linkpointFieldLabel] so TalkBack announces a persistent accessible name even when
 * [label] is omitted (for example, compact single-row inputs paired with an adjacent button or an
 * external header label). On `OutlinedTextField`, setting `contentDescription` can override merged
 * [label] text in some TalkBack versions; prefer [label] for standard form inputs and supply
 * [accessibilityLabel] only when [label] is `null` or when intentionally overriding the spoken
 * name.
 */
@Composable
fun ThemedTextField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    readOnly: Boolean = false,
    textStyle: TextStyle = LocalTextStyle.current,
    label: (@Composable () -> Unit)? = null,
    placeholder: (@Composable () -> Unit)? = null,
    leadingIcon: (@Composable () -> Unit)? = null,
    trailingIcon: (@Composable () -> Unit)? = null,
    supportingText: (@Composable () -> Unit)? = null,
    isError: Boolean = false,
    errorMessage: String? = null,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
    singleLine: Boolean = false,
    maxLines: Int = if (singleLine) 1 else Int.MAX_VALUE,
    minLines: Int = 1,
    shape: Shape? = null,
    accessibilityLabel: String? = null,
) {
    val look = LocalLinkpointLook.current
    val cs = MaterialTheme.colorScheme
    val effectiveIsError = isError || !errorMessage.isNullOrBlank()
    val resolvedSupportingText: (@Composable () -> Unit)? =
        supportingText
            ?: errorMessage
                ?.takeIf { it.isNotBlank() }
                ?.let { message ->
                    {
                        Text(
                            text = message,
                            modifier = Modifier.linkpointPoliteStatus(),
                        )
                    }
                }
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier
            .linkpointFieldLabel(accessibilityLabel)
            .linkpointFieldError(errorMessage),
        enabled = enabled,
        readOnly = readOnly,
        textStyle = textStyle,
        label = label,
        placeholder = placeholder,
        leadingIcon = leadingIcon,
        trailingIcon = trailingIcon,
        supportingText = resolvedSupportingText,
        isError = effectiveIsError,
        visualTransformation = visualTransformation,
        keyboardOptions = keyboardOptions,
        keyboardActions = keyboardActions,
        singleLine = singleLine,
        maxLines = maxLines,
        minLines = minLines,
        shape = shape ?: look.inputShape,
        colors = OutlinedTextFieldDefaults.colors(
            focusedContainerColor = look.inputContainer,
            unfocusedContainerColor = look.inputContainer,
            focusedBorderColor = look.inputFocusedBorder,
            unfocusedBorderColor = look.inputUnfocusedBorder,
            focusedTextColor = look.inputTextColor,
            unfocusedTextColor = look.inputTextColor,
            focusedPlaceholderColor = look.inputPlaceholderColor,
            unfocusedPlaceholderColor = look.inputPlaceholderColor,
            focusedLabelColor = look.inputFocusedBorder,
            unfocusedLabelColor = look.inputPlaceholderColor,
            cursorColor = look.inputFocusedBorder,
            errorBorderColor = cs.error,
            errorLabelColor = cs.error,
        ),
    )
}

/**
 * Accessible look-driven modal dialog wrapper replacing raw Material 3 `AlertDialog` across
 * screens. Wraps [title] with `Modifier.semantics { heading() }` for TalkBack heading navigation
 * (WCAG 2.2 SC 1.3.1, SC 2.4.6), enforces 48dp minimum action button heights, and applies
 * [LocalLinkpointLook.current.panelShape] by default.
 */
@Composable
fun ThemedAlertDialog(
    onDismissRequest: () -> Unit,
    confirmButton: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    dismissButton: (@Composable () -> Unit)? = null,
    icon: (@Composable () -> Unit)? = null,
    title: (@Composable () -> Unit)? = null,
    text: (@Composable () -> Unit)? = null,
    shape: Shape? = null,
    containerColor: Color = AlertDialogDefaults.containerColor,
    iconContentColor: Color = AlertDialogDefaults.iconContentColor,
    titleContentColor: Color = AlertDialogDefaults.titleContentColor,
    textContentColor: Color = AlertDialogDefaults.textContentColor,
    tonalElevation: Dp = AlertDialogDefaults.TonalElevation,
    properties: DialogProperties = DialogProperties(),
    playTransitionSound: Boolean = true,
) {
    val look = LocalLinkpointLook.current
    val resolvedShape = shape ?: look.panelShape
    val performUiAudio = rememberUiAudioPerformer()
    var openCueEmitted by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        if (playTransitionSound && !openCueEmitted) {
            openCueEmitted = true
            performUiAudio(UiInteractionSound.DRAWER_OPEN)
        }
    }
    var closeCueEmitted by remember { mutableStateOf(false) }
    val handleDismissRequest: () -> Unit = {
        if (playTransitionSound && !closeCueEmitted) {
            closeCueEmitted = true
            performUiAudio(UiInteractionSound.DRAWER_CLOSE)
        }
        onDismissRequest()
    }
    AlertDialog(
        onDismissRequest = handleDismissRequest,
        confirmButton = {
            SyncDialogWindowSystemBars()
            Box(
                modifier = Modifier.defaultMinSize(minHeight = AccessibleControlsDefaults.MIN_CONTROL_ROW_HEIGHT),
                contentAlignment = Alignment.Center,
            ) {
                confirmButton()
            }
        },
        modifier = modifier,
        dismissButton = dismissButton?.let { dismissContent ->
            {
                Box(
                    modifier = Modifier.defaultMinSize(minHeight = AccessibleControlsDefaults.MIN_CONTROL_ROW_HEIGHT),
                    contentAlignment = Alignment.Center,
                ) {
                    dismissContent()
                }
            }
        },
        icon = icon,
        title = title?.let { titleContent ->
            {
                Box(modifier = Modifier.semantics { heading() }) {
                    titleContent()
                }
            }
        },
        text = text,
        shape = resolvedShape,
        containerColor = containerColor,
        iconContentColor = iconContentColor,
        titleContentColor = titleContentColor,
        textContentColor = textContentColor,
        tonalElevation = tonalElevation,
        properties = properties,
    )
}

/**
 * Semantic look-driven chip wrapper replacing raw Material 3 `FilterChip` and `AssistChip` across
 * screen files. Applies [LocalLinkpointLook] chip shape, border, and WCAG-verified active/inactive
 * colors while preserving >= 48dp minimum touch target size.
 */
@Composable
fun ThemedChip(
    onClick: () -> Unit,
    label: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    selected: Boolean? = null,
    enabled: Boolean = true,
    leadingIcon: (@Composable () -> Unit)? = null,
    shape: Shape? = null,
    playInteractionSound: Boolean = true,
    respectLookChips: Boolean = false,
) {
    val look = LocalLinkpointLook.current
    if (respectLookChips && !look.chipsEnabled) return
    val performUiAudio = rememberUiAudioPerformer()
    val resolvedShape = shape ?: look.chipShape
    val interactionSource = remember { MutableInteractionSource() }
    val sizedModifier = modifier
        .minimumInteractiveComponentSize()
        .linkpointFocusRingIndicator(interactionSource)

    CompositionLocalProvider(LocalFocusRingShape provides resolvedShape) {
        if (selected != null) {
            FilterChip(
                selected = selected,
                onClick = {
                    if (playInteractionSound) {
                        performUiAudio(UiInteractionSound.SELECTION_TICK)
                    }
                    onClick()
                },
                label = label,
                modifier = sizedModifier,
                enabled = enabled,
                leadingIcon = leadingIcon,
                shape = resolvedShape,
                interactionSource = interactionSource,
                colors = FilterChipDefaults.filterChipColors(
                    containerColor = look.chipInactiveContainer,
                    labelColor = look.chipInactiveContent,
                    iconColor = look.chipInactiveContent,
                    selectedContainerColor = look.chipActiveContainer,
                    selectedLabelColor = look.chipActiveContent,
                    selectedLeadingIconColor = look.chipActiveContent,
                ),
                border = FilterChipDefaults.filterChipBorder(
                    enabled = enabled,
                    selected = selected,
                    borderColor = look.chipBorderColor,
                    selectedBorderColor = look.chipActiveContainer,
                    borderWidth = look.controlBorderWidth,
                    selectedBorderWidth = look.controlBorderWidth,
                ),
            )
        } else {
            AssistChip(
                onClick = {
                    if (playInteractionSound) {
                        performUiAudio(UiInteractionSound.BUTTON_TAP)
                    }
                    onClick()
                },
                label = label,
                modifier = sizedModifier,
                enabled = enabled,
                leadingIcon = leadingIcon,
                shape = resolvedShape,
                interactionSource = interactionSource,
                colors = AssistChipDefaults.assistChipColors(
                    containerColor = look.chipInactiveContainer,
                    labelColor = look.chipInactiveContent,
                    leadingIconContentColor = look.chipInactiveContent,
                ),
                border = AssistChipDefaults.assistChipBorder(
                    enabled = enabled,
                    borderColor = look.chipBorderColor,
                    borderWidth = look.controlBorderWidth,
                ),
            )
        }
    }
}

/**
 * Standalone skin-native interactive switch wrapping [SkinSwitchIndicator] with >= 48dp touch
 * target, haptics, and `Role.Switch` semantics for inline toggle slots where a full
 * [ThemedSwitchRow] is not applicable.
 */
@Composable
fun ThemedSwitch(
    checked: Boolean,
    onCheckedChange: ((Boolean) -> Unit)?,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    if (onCheckedChange == null) {
        SkinSwitchIndicator(checked = checked, enabled = enabled, modifier = modifier)
        return
    }
    val look = LocalLinkpointLook.current
    val view = LocalView.current
    val hapticsEnabled = LocalHapticsEnabled.current
    val performUiAudio = rememberUiAudioPerformer()
    CompositionLocalProvider(LocalFocusRingShape provides look.controlTrackShape) {
        Box(
            modifier = modifier
                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                .toggleable(
                    value = checked,
                    enabled = enabled,
                    role = Role.Switch,
                    onValueChange = { next ->
                        LinkpointHaptics.performToggle(view, next, hapticsEnabled)
                        onCheckedChange(next)
                        LinkpointUiAudio.performToggle(performUiAudio, next)
                    },
                ),
            contentAlignment = Alignment.Center,
        ) {
            SkinSwitchIndicator(checked = checked, enabled = enabled)
        }
    }
}

/**
 * Semantic look-driven card surface reading [LocalLinkpointLook] for shape, surface color,
 * WCAG-verified content color, border, elevation, left accent bar (`CAP` / `FLAT`),
 * top hairline rule (`RULE`), and bottom hairline rule (`QUIET`).
 *
 * When [onClick] is supplied, guarantees >= 48dp touch target height and `Role.Button`
 * TalkBack semantics.
 */
@Composable
fun ThemedCard(
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    shape: Shape? = null,
    containerColor: Color? = null,
    contentColor: Color? = null,
    border: BorderStroke? = null,
    useDefaultBorder: Boolean = true,
    tonalElevation: Dp? = null,
    shadowElevation: Dp? = null,
    accentBarColor: Color? = null,
    contentPadding: PaddingValues = PaddingValues(0.dp),
    playInteractionSound: Boolean = true,
    content: @Composable ColumnScope.() -> Unit,
) {
    val look = LocalLinkpointLook.current
    val layout = LocalLinkpointLayout.current
    val lp = LocalLinkpoint.current
    val cs = MaterialTheme.colorScheme
    val glassEnabled = LocalGlassEffectsEnabled.current
    val resolvedShape = shape ?: look.cardShape
    val resolvedContainer = containerColor ?: look.cardSurface
    val resolvedContent = contentColor ?: look.cardContentColor
    val resolvedBorder = border ?: if (useDefaultBorder) look.cardBorder else null
    val resolvedTonalElevation = tonalElevation ?: look.cardElevation
    val resolvedShadowElevation = shadowElevation ?: look.cardElevation
    val accentWidth = look.cardAccentBarWidth
    val resolvedAccentColor = accentBarColor ?: look.cardAccentBarColor
    val topRuleWidth = look.cardTopRuleWidth
    val bottomRuleWidth = look.cardBottomRuleWidth
    val ruleColor = look.headerDividerColor
    val highlightColor = if (lp.isLight) cs.surfaceContainerLowest else cs.onSurface
    val shadowColor = cs.scrim
    val useShaderBackdrop = resolvedContainer != Color.Transparent &&
        glassEnabled &&
        (look.surfaceTreatment == SurfaceTreatment.GLOSS || look.surfaceTreatment == SurfaceTreatment.FROSTED)

    val surfaceTreatmentModifier = when {
        resolvedContainer == Color.Transparent -> Modifier

        look.surfaceTreatment == SurfaceTreatment.BEVEL -> Modifier.drawBehind {
            drawRect(
                brush = Brush.verticalGradient(
                    colorStops = arrayOf(
                        0.0f to highlightColor.copy(alpha = if (lp.isLight) 0.16f else 0.08f),
                        0.5f to Color.Transparent,
                        1.0f to shadowColor.copy(alpha = 0.09f),
                    ),
                ),
            )
            val edgePx = 1.dp.toPx()
            drawRect(
                color = highlightColor.copy(alpha = if (lp.isLight) 0.48f else 0.22f),
                topLeft = Offset.Zero,
                size = Size(size.width, edgePx),
            )
            drawRect(
                color = shadowColor.copy(alpha = 0.24f),
                topLeft = Offset(0f, size.height - edgePx),
                size = Size(size.width, edgePx),
            )
        }

        look.surfaceTreatment == SurfaceTreatment.GLOSS && glassEnabled -> Modifier.frutigerAeroGloss(
            base = resolvedContainer,
            accent = cs.primary,
            highlight = highlightColor,
            cornerRadius = layout.cornerMedium,
            glassEnabled = true,
        )

        look.surfaceTreatment == SurfaceTreatment.GLOSS -> Modifier.drawBehind {
            val sheenHeight = size.height * 0.48f
            drawRect(
                brush = Brush.verticalGradient(
                    colorStops = arrayOf(
                        0.0f to highlightColor.copy(alpha = if (lp.isLight) 0.20f else 0.11f),
                        0.85f to highlightColor.copy(alpha = if (lp.isLight) 0.05f else 0.02f),
                        1.0f to Color.Transparent,
                    ),
                    startY = 0f,
                    endY = sheenHeight,
                ),
                topLeft = Offset.Zero,
                size = Size(size.width, sheenHeight),
            )
            val edgePx = 1.dp.toPx()
            drawRect(
                color = highlightColor.copy(alpha = if (lp.isLight) 0.42f else 0.22f),
                topLeft = Offset.Zero,
                size = Size(size.width, edgePx),
            )
        }

        look.surfaceTreatment == SurfaceTreatment.FROSTED && glassEnabled -> Modifier.liquidGlassSurface(
            tint = resolvedContainer.copy(alpha = 0.82f),
            accent = cs.primary,
            highlight = highlightColor,
            cornerRadius = layout.cornerMedium,
            isLight = lp.isLight,
            refractionStrength = 0.85f,
            glassEnabled = true,
            borderColor = cs.outlineVariant,
        )

        look.surfaceTreatment == SurfaceTreatment.FROSTED -> Modifier.drawBehind {
            val edgePx = 1.dp.toPx()
            drawRect(
                color = highlightColor.copy(alpha = 0.16f),
                topLeft = Offset.Zero,
                size = Size(size.width, edgePx),
            )
        }

        else -> Modifier
    }

    val decorationModifier = Modifier.drawWithContent {
        drawContent()
        if (accentWidth > 0.dp && resolvedAccentColor != Color.Transparent) {
            val barPx = accentWidth.toPx()
            val xOffset = if (layoutDirection == LayoutDirection.Rtl) size.width - barPx else 0f
            drawRect(
                color = resolvedAccentColor,
                topLeft = Offset(xOffset, 0f),
                size = Size(barPx, size.height),
            )
        }
        if (topRuleWidth > 0.dp) {
            val rulePx = topRuleWidth.toPx()
            drawRect(
                color = ruleColor,
                topLeft = Offset.Zero,
                size = Size(size.width, rulePx),
            )
        }
        if (bottomRuleWidth > 0.dp) {
            val rulePx = bottomRuleWidth.toPx()
            drawRect(
                color = ruleColor,
                topLeft = Offset(0f, size.height - rulePx),
                size = Size(size.width, rulePx),
            )
        }
    }

    val surfaceColor = when {
        useShaderBackdrop -> Color.Transparent
        look.surfaceTreatment == SurfaceTreatment.FROSTED && !glassEnabled -> resolvedContainer.copy(alpha = 1f)
        else -> resolvedContainer
    }
    val surfaceBorder = if (useShaderBackdrop) null else resolvedBorder

    val body: @Composable () -> Unit = {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .then(surfaceTreatmentModifier)
                .then(decorationModifier)
                .padding(start = accentWidth)
                .padding(contentPadding),
            content = content,
        )
    }

    if (onClick != null) {
        val performUiAudio = rememberUiAudioPerformer()
        val interactionSource = remember { MutableInteractionSource() }
        CompositionLocalProvider(LocalFocusRingShape provides resolvedShape) {
            Surface(
                onClick = {
                    if (playInteractionSound) {
                        performUiAudio(UiInteractionSound.BUTTON_TAP)
                    }
                    onClick()
                },
                modifier = modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .linkpointFocusRingIndicator(interactionSource)
                    .semantics { role = Role.Button },
                shape = resolvedShape,
                color = surfaceColor,
                contentColor = resolvedContent,
                tonalElevation = if (useShaderBackdrop) 0.dp else resolvedTonalElevation,
                shadowElevation = resolvedShadowElevation,
                border = surfaceBorder,
                interactionSource = interactionSource,
                content = {
                    CompositionLocalProvider(LocalFocusRingShape provides look.tileShape) {
                        body()
                    }
                },
            )
        }
    } else {
        Surface(
            modifier = modifier,
            shape = resolvedShape,
            color = surfaceColor,
            contentColor = resolvedContent,
            tonalElevation = if (useShaderBackdrop) 0.dp else resolvedTonalElevation,
            shadowElevation = resolvedShadowElevation,
            border = surfaceBorder,
            content = body,
        )
    }
}

/**
 * Semantic look-driven content column that enforces the active layout pack's reading
 * [app.linkpoint.viewer.theme.ResolvedLook.measure] (centered max width when non-null, such as
 * Press's 520dp column), [app.linkpoint.viewer.theme.ResolvedLook.spacingUnit] default padding,
 * [app.linkpoint.viewer.theme.ResolvedLook.listSpacing] vertical spacing, and optional tonal
 * [recessed] (`surfaceDim`) or [highlighted] (`surfaceBright`) backdrop.
 */
@Composable
fun ThemedContentColumn(
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues? = null,
    verticalSpacing: Dp? = null,
    horizontalAlignment: Alignment.Horizontal = Alignment.Start,
    recessed: Boolean = false,
    highlighted: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
    val look = LocalLinkpointLook.current
    val resolvedPadding = contentPadding ?: PaddingValues(look.spacingUnit)
    val resolvedSpacing = verticalSpacing ?: look.listSpacing
    val maxMeasure = look.measure
    val backdropModifier = when {
        highlighted -> Modifier.background(look.highlightedSurface)
        recessed -> Modifier.background(look.recessedSurface)
        else -> Modifier
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .then(backdropModifier),
        contentAlignment = Alignment.TopCenter,
    ) {
        Column(
            modifier = Modifier
                .then(if (maxMeasure != null) Modifier.widthIn(max = maxMeasure) else Modifier)
                .fillMaxWidth()
                .padding(resolvedPadding),
            verticalArrangement = Arrangement.spacedBy(resolvedSpacing),
            horizontalAlignment = horizontalAlignment,
            content = content,
        )
    }
}

/**
 * Focus-ring-aware wrapper around Material 3 [IconButton].
 *
 * Material 3 [IconButton] manages its own ripple indication internally and ignores
 * `LocalIndication`. This wrapper wires a shared [MutableInteractionSource] into both the
 * underlying [IconButton] and [Modifier.linkpointFocusRingIndicator] using
 * [LocalLinkpointLook.current.buttonShape] while enforcing a >= 48.dp touch target
 * (WCAG 2.2 SC 2.4.7, 1.4.11, 2.4.13, 2.5.8).
 */
@Composable
fun ThemedIconButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    colors: IconButtonColors = IconButtonDefaults.iconButtonColors(),
    interactionSource: MutableInteractionSource? = null,
    playInteractionSound: Boolean = true,
    content: @Composable () -> Unit,
) {
    val performUiAudio = rememberUiAudioPerformer()
    val buttonShape = LocalLinkpointLook.current.buttonShape
    val resolvedInteractionSource = interactionSource ?: remember { MutableInteractionSource() }
    val sizedModifier = modifier
        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
        .minimumInteractiveComponentSize()
        .linkpointFocusRingIndicator(resolvedInteractionSource, shape = buttonShape)

    CompositionLocalProvider(LocalFocusRingShape provides buttonShape) {
        IconButton(
            onClick = {
                if (playInteractionSound) {
                    performUiAudio(UiInteractionSound.BUTTON_TAP)
                }
                onClick()
            },
            modifier = sizedModifier,
            enabled = enabled,
            colors = colors,
            interactionSource = resolvedInteractionSource,
            content = content,
        )
    }
}

/**
 * Focus-ring-aware wrapper around Material 3 [FilledTonalIconButton].
 *
 * Wires a shared [MutableInteractionSource] into both [FilledTonalIconButton] and
 * [Modifier.linkpointFocusRingIndicator] with [shape] (defaulting to
 * [LocalLinkpointLook.current.buttonShape]) while enforcing a >= 48.dp touch target
 * (WCAG 2.2 SC 2.4.7, 1.4.11, 2.4.13, 2.5.8).
 */
@Composable
fun ThemedFilledTonalIconButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    shape: Shape = LocalLinkpointLook.current.buttonShape,
    colors: IconButtonColors = IconButtonDefaults.filledTonalIconButtonColors(),
    interactionSource: MutableInteractionSource? = null,
    playInteractionSound: Boolean = true,
    content: @Composable () -> Unit,
) {
    val performUiAudio = rememberUiAudioPerformer()
    val resolvedInteractionSource = interactionSource ?: remember { MutableInteractionSource() }
    val sizedModifier = modifier
        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
        .minimumInteractiveComponentSize()
        .linkpointFocusRingIndicator(resolvedInteractionSource, shape = shape)

    CompositionLocalProvider(LocalFocusRingShape provides shape) {
        FilledTonalIconButton(
            onClick = {
                if (playInteractionSound) {
                    performUiAudio(UiInteractionSound.BUTTON_TAP)
                }
                onClick()
            },
            modifier = sizedModifier,
            enabled = enabled,
            shape = shape,
            colors = colors,
            interactionSource = resolvedInteractionSource,
            content = content,
        )
    }
}

/**
 * Focus-ring-aware wrapper around Material 3 [DropdownMenuItem].
 *
 * Wires a shared [MutableInteractionSource] into both [DropdownMenuItem] and
 * [Modifier.linkpointFocusRingIndicator] using the active look's [app.linkpoint.viewer.theme.ResolvedLook.tileShape]
 * while enforcing a >= 48.dp minimum height (WCAG 2.2 SC 2.4.7, 1.4.11, 2.4.13, 2.5.8).
 */
@Composable
fun ThemedDropdownMenuItem(
    text: @Composable () -> Unit,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    leadingIcon: (@Composable () -> Unit)? = null,
    trailingIcon: (@Composable () -> Unit)? = null,
    enabled: Boolean = true,
    colors: MenuItemColors = MenuDefaults.itemColors(),
    contentPadding: PaddingValues? = null,
    interactionSource: MutableInteractionSource? = null,
    playInteractionSound: Boolean = true,
) {
    val look = LocalLinkpointLook.current
    val resolvedContentPadding = contentPadding ?: look.densityTokens.menuItemContentPadding
    val performUiAudio = rememberUiAudioPerformer()
    val resolvedInteractionSource = interactionSource ?: remember { MutableInteractionSource() }
    val sizedModifier = modifier
        .defaultMinSize(minHeight = look.densityTokens.minTouchTarget)
        .minimumInteractiveComponentSize()
        .linkpointFocusRingIndicator(resolvedInteractionSource, shape = look.tileShape)

    CompositionLocalProvider(LocalFocusRingShape provides look.tileShape) {
        DropdownMenuItem(
            text = text,
            onClick = {
                if (playInteractionSound) {
                    performUiAudio(UiInteractionSound.BUTTON_TAP)
                }
                onClick()
            },
            modifier = sizedModifier,
            leadingIcon = leadingIcon,
            trailingIcon = trailingIcon,
            enabled = enabled,
            colors = colors,
            contentPadding = resolvedContentPadding,
            interactionSource = resolvedInteractionSource,
        )
    }
}

/**
 * Focus-ring-aware wrapper around Material 3 clickable [Surface].
 *
 * Wires a shared [MutableInteractionSource] into both clickable [Surface] and
 * [Modifier.linkpointFocusRingIndicator] using [shape] while enforcing a >= 48.dp touch target
 * and resetting [LocalFocusRingShape] for nested children (WCAG 2.2 SC 2.4.7, 1.4.11, 2.4.13).
 */
@Composable
fun ThemedClickableSurface(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    shape: Shape = RectangleShape,
    color: Color = MaterialTheme.colorScheme.surface,
    contentColor: Color = contentColorFor(color),
    tonalElevation: Dp = 0.dp,
    shadowElevation: Dp = 0.dp,
    border: BorderStroke? = null,
    contentPadding: PaddingValues? = null,
    interactionSource: MutableInteractionSource? = null,
    playInteractionSound: Boolean = true,
    content: @Composable () -> Unit,
) {
    val look = LocalLinkpointLook.current
    val performUiAudio = rememberUiAudioPerformer()
    val resolvedInteractionSource = interactionSource ?: remember { MutableInteractionSource() }
    val sizedModifier = modifier
        .defaultMinSize(
            minWidth = look.densityTokens.minTouchTarget,
            minHeight = look.densityTokens.minTouchTarget,
        )
        .minimumInteractiveComponentSize()
        .linkpointFocusRingIndicator(resolvedInteractionSource, shape = shape)

    CompositionLocalProvider(LocalFocusRingShape provides shape) {
        Surface(
            onClick = {
                if (playInteractionSound) {
                    performUiAudio(UiInteractionSound.BUTTON_TAP)
                }
                onClick()
            },
            modifier = sizedModifier,
            enabled = enabled,
            shape = shape,
            color = color,
            contentColor = contentColor,
            tonalElevation = tonalElevation,
            shadowElevation = shadowElevation,
            border = border,
            interactionSource = resolvedInteractionSource,
            content = {
                CompositionLocalProvider(LocalFocusRingShape provides look.tileShape) {
                    if (contentPadding != null) {
                        Box(modifier = Modifier.padding(contentPadding)) {
                            content()
                        }
                    } else {
                        content()
                    }
                }
            },
        )
    }
}
