package app.linkpoint.viewer.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonColors
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ChipColors
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBoxScope
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonColors
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.MenuItemColors
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.PrimaryScrollableTabRow
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.SelectableChipColors
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRowDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextFieldColors
import androidx.compose.material3.VerticalDivider
import androidx.compose.material3.contentColorFor
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsPropertyReceiver
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.PopupProperties
import app.linkpoint.viewer.theme.CardStyle
import app.linkpoint.viewer.theme.ColorContrast
import app.linkpoint.viewer.theme.ContainerTone
import app.linkpoint.viewer.theme.ContrastSafeContainerColors
import app.linkpoint.viewer.theme.LocalFocusRingShape
import app.linkpoint.viewer.theme.LocalGlassEffectsEnabled
import app.linkpoint.viewer.theme.LocalLinkpoint
import app.linkpoint.viewer.theme.LocalLinkpointLayout
import app.linkpoint.viewer.theme.LocalLinkpointLook
import app.linkpoint.viewer.theme.LookResolver
import app.linkpoint.viewer.theme.MAX_SUBTLE_CONTAINER_TINT_ALPHA
import app.linkpoint.viewer.theme.NavChrome
import app.linkpoint.viewer.theme.ResolvedLook
import app.linkpoint.viewer.theme.ShadowPolicy
import app.linkpoint.viewer.theme.SurfaceTreatment
import app.linkpoint.viewer.theme.linkpointFocusRingIndicator
import app.linkpoint.viewer.theme.opaqueContainerColors
import app.linkpoint.viewer.theme.subtleContainerTint

/** Semantic visual emphasis variants for [ThemedButton]. */
enum class ThemedButtonVariant {
    PRIMARY,
    TONAL,
    OUTLINED,
    TEXT,
}

internal fun buildThemedButtonStateSemantics(
    checked: Boolean? = null,
    selected: Boolean? = null,
    stateDescription: String? = null,
    semanticsRole: Role? = null,
): (SemanticsPropertyReceiver.() -> Unit)? {
    require(checked == null || selected == null) {
        "ThemedButton cannot specify both checked and selected state semantics."
    }
    if (checked == null && selected == null && stateDescription == null && semanticsRole == null) {
        return null
    }
    return {
        if (checked != null) {
            toggleableState = ToggleableState(checked)
        }
        if (selected != null) {
            this.selected = selected
        }
        if (semanticsRole != null) {
            role = semanticsRole
        }
        if (stateDescription != null) {
            this.stateDescription = stateDescription
        }
    }
}

/**
 * Semantic look-driven button wrapper replacing raw Material 3 `Button`, `FilledTonalButton`,
 * `OutlinedButton`, and `TextButton` across screen files.
 *
 * Reads [LocalLinkpointLook] for shape, borders, and WCAG 2.2 AA verified colors, while
 * guaranteeing >= 48dp minimum touch target size and TalkBack `Role.Button` semantics.
 * Optional [checked], [selected], [stateDescription], and [semanticsRole] expose toggle,
 * selection, or disclosure state to assistive technologies (WCAG 2.2 SC 4.1.2).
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
    checked: Boolean? = null,
    selected: Boolean? = null,
    stateDescription: String? = null,
    semanticsRole: Role? = null,
    content: @Composable RowScope.() -> Unit,
) {
    val stateSemantics = buildThemedButtonStateSemantics(
        checked = checked,
        selected = selected,
        stateDescription = stateDescription,
        semanticsRole = semanticsRole,
    )
    val look = LocalLinkpointLook.current
    val resolvedContentPadding = contentPadding ?: when (variant) {
        ThemedButtonVariant.TEXT -> look.densityTokens.textButtonContentPadding

        ThemedButtonVariant.PRIMARY,
        ThemedButtonVariant.TONAL,
        ThemedButtonVariant.OUTLINED,
        -> look.densityTokens.buttonContentPadding
    }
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
        .then(if (stateSemantics != null) Modifier.semantics(properties = stateSemantics) else Modifier)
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

    val stateTokens = ThemedControlStateTokens.resolve(look, cs)
    val resolvedColors = colors ?: resolveThemedButtonColors(variant, look, cs, stateTokens)

    CompositionLocalProvider(LocalFocusRingShape provides resolvedShape) {
        when (variant) {
            ThemedButtonVariant.PRIMARY -> Button(
                onClick = wrappedOnClick,
                modifier = sizedModifier,
                enabled = enabled,
                shape = resolvedShape,
                colors = resolvedColors,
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
                colors = resolvedColors,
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
                colors = resolvedColors,
                border = border ?: resolveThemedOutlinedButtonBorder(
                    enabled = enabled,
                    isRetroBevel = isRetroBevel,
                    look = look,
                    stateTokens = stateTokens,
                ),
                contentPadding = resolvedContentPadding,
                interactionSource = resolvedInteractionSource,
                content = content,
            )

            ThemedButtonVariant.TEXT -> TextButton(
                onClick = wrappedOnClick,
                modifier = sizedModifier,
                enabled = enabled,
                shape = resolvedShape,
                colors = resolvedColors,
                border = border,
                contentPadding = resolvedContentPadding,
                interactionSource = resolvedInteractionSource,
                content = content,
            )
        }
    }
}

@Composable
internal fun resolveThemedButtonColors(
    variant: ThemedButtonVariant,
    look: ResolvedLook,
    colorScheme: ColorScheme,
    stateTokens: ThemedControlStateTokens = ThemedControlStateTokens.resolve(look, colorScheme),
): ButtonColors = when (variant) {
    ThemedButtonVariant.PRIMARY -> ButtonDefaults.buttonColors(
        containerColor = look.primaryButtonContainer,
        contentColor = look.primaryButtonContent,
        disabledContainerColor = stateTokens.buttonPrimaryDisabledContainerColor,
        disabledContentColor = stateTokens.buttonPrimaryDisabledContentColor,
    )

    ThemedButtonVariant.TONAL -> ButtonDefaults.filledTonalButtonColors(
        containerColor = look.tonalButtonContainer,
        contentColor = look.tonalButtonContent,
        disabledContainerColor = stateTokens.buttonTonalDisabledContainerColor,
        disabledContentColor = stateTokens.buttonTonalDisabledContentColor,
    )

    ThemedButtonVariant.OUTLINED -> ButtonDefaults.outlinedButtonColors(
        containerColor = Color.Transparent,
        contentColor = look.outlinedButtonContent,
        disabledContainerColor = stateTokens.buttonOutlinedDisabledContainerColor,
        disabledContentColor = stateTokens.buttonOutlinedDisabledContentColor,
    )

    ThemedButtonVariant.TEXT -> ButtonDefaults.textButtonColors(
        containerColor = Color.Transparent,
        contentColor = look.textButtonContent,
        disabledContainerColor = stateTokens.buttonTextDisabledContainerColor,
        disabledContentColor = stateTokens.buttonTextDisabledContentColor,
    )
}

internal fun resolveThemedOutlinedButtonBorder(
    enabled: Boolean,
    isRetroBevel: Boolean,
    look: ResolvedLook,
    stateTokens: ThemedControlStateTokens,
): BorderStroke? = if (isRetroBevel) {
    null
} else {
    BorderStroke(
        width = look.controlBorderWidth,
        color = if (enabled) {
            look.outlinedButtonBorder
        } else {
            stateTokens.buttonOutlinedDisabledBorderColor
        },
    )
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
    val resolvedSupportingText = resolveThemedTextFieldSupportingText(
        supportingText = supportingText,
        errorMessage = errorMessage,
    )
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
        colors = resolveThemedTextFieldColors(look, cs),
    )
}

@Composable
internal fun resolveThemedTextFieldColors(
    look: ResolvedLook,
    colorScheme: ColorScheme,
): TextFieldColors {
    val stateTokens = ThemedControlStateTokens.resolve(look, colorScheme)
    return OutlinedTextFieldDefaults.colors(
        focusedContainerColor = look.inputContainer,
        unfocusedContainerColor = look.inputContainer,
        disabledContainerColor = stateTokens.disabledContainerColor,
        errorContainerColor = stateTokens.errorContainerColor,
        focusedBorderColor = look.inputFocusedBorder,
        unfocusedBorderColor = look.inputUnfocusedBorder,
        disabledBorderColor = stateTokens.disabledBorderColor,
        errorBorderColor = stateTokens.errorBorderColor,
        focusedTextColor = look.inputTextColor,
        unfocusedTextColor = look.inputTextColor,
        disabledTextColor = stateTokens.disabledTextColor,
        errorTextColor = stateTokens.errorTextColor,
        focusedPlaceholderColor = look.inputPlaceholderColor,
        unfocusedPlaceholderColor = look.inputPlaceholderColor,
        disabledPlaceholderColor = stateTokens.disabledPlaceholderColor,
        errorPlaceholderColor = stateTokens.errorPlaceholderColor,
        focusedLabelColor = look.inputFocusedBorder,
        unfocusedLabelColor = look.inputPlaceholderColor,
        disabledLabelColor = stateTokens.disabledLabelColor,
        errorLabelColor = stateTokens.errorLabelColor,
        focusedLeadingIconColor = look.inputPlaceholderColor,
        unfocusedLeadingIconColor = look.inputPlaceholderColor,
        disabledLeadingIconColor = stateTokens.disabledLeadingIconColor,
        errorLeadingIconColor = stateTokens.errorLeadingIconColor,
        focusedTrailingIconColor = look.inputPlaceholderColor,
        unfocusedTrailingIconColor = look.inputPlaceholderColor,
        disabledTrailingIconColor = stateTokens.disabledTrailingIconColor,
        errorTrailingIconColor = stateTokens.errorTrailingIconColor,
        focusedSupportingTextColor = colorScheme.onSurfaceVariant,
        unfocusedSupportingTextColor = colorScheme.onSurfaceVariant,
        disabledSupportingTextColor = stateTokens.disabledSupportingTextColor,
        errorSupportingTextColor = stateTokens.errorSupportingTextColor,
        cursorColor = look.inputFocusedBorder,
        errorCursorColor = stateTokens.errorCursorColor,
    )
}

@Composable
fun ThemedTextField(
    value: TextFieldValue,
    onValueChange: (TextFieldValue) -> Unit,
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
    val resolvedSupportingText = resolveThemedTextFieldSupportingText(
        supportingText = supportingText,
        errorMessage = errorMessage,
    )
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
        colors = resolveThemedTextFieldColors(look, cs),
    )
}

private fun resolveThemedTextFieldSupportingText(
    supportingText: (@Composable () -> Unit)?,
    errorMessage: String?,
): (@Composable () -> Unit)? {
    val nonBlankError = errorMessage?.takeIf { it.isNotBlank() }
    return when {
        supportingText != null && nonBlankError != null -> {
            {
                Box(modifier = Modifier.linkpointPoliteStatus()) {
                    supportingText()
                }
            }
        }

        supportingText != null -> supportingText

        nonBlankError != null -> {
            {
                ThemedInlineStatusText(
                    text = nonBlankError,
                    color = LocalContentColor.current,
                    style = LocalTextStyle.current,
                )
            }
        }

        else -> null
    }
}

/**
 * Accessible layout-pack modal alert dialog built on [ThemedDialog].
 *
 * Applies active layout-pack chrome (`modalChromeTokens`, `themedChromeSurfaceDecoration`,
 * `PanelSpineContainer`), TalkBack `paneTitle`, initial header focus and restoration via
 * [NonModalPanelFocusEffect], Escape dismissal via [shouldDismissOverlayOnKeyEvent],
 * `safeAreaChromePadding()`, `imePadding()`, optional vertical body scrolling via [scrollableBody],
 * `Modifier.semantics { heading() }` on [title], and 48dp minimum action button heights.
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
    containerColor: Color = Color.Unspecified,
    iconContentColor: Color = Color.Unspecified,
    titleContentColor: Color = Color.Unspecified,
    textContentColor: Color = Color.Unspecified,
    tonalElevation: Dp = Dp.Unspecified,
    properties: DialogProperties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    playTransitionSound: Boolean = true,
    scrollableBody: Boolean = true,
    canDismiss: Boolean = true,
    paneTitleText: String = "Dialog",
    headerFocusRequester: FocusRequester = remember { FocusRequester() },
    restoreFocusRequester: FocusRequester? = null,
    focusKey: Any? = Unit,
) {
    val accentColor = MaterialTheme.colorScheme.primary
    ThemedDialog(
        onDismissRequest = onDismissRequest,
        headerContent = { style, focusRequester, _ ->
            if (style.topStripHeight > 0.dp) {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(style.topStripHeight)
                        .background(accentColor),
                )
            }
            if (icon != null || title != null) {
                val headerBgModifier = when {
                    style.useMacAquaPinstripeHeader -> Modifier.macAquaPinstripe()
                    style.headerBackground != Color.Transparent -> Modifier.background(style.headerBackground)
                    else -> Modifier
                }
                val resolvedTitleColor = if (titleContentColor != Color.Unspecified) {
                    titleContentColor
                } else {
                    style.titleColor
                }
                val resolvedIconColor = if (iconContentColor != Color.Unspecified) {
                    iconContentColor
                } else {
                    resolvedTitleColor
                }
                val headerSpacing = if (style.headerSpacing > 0.dp) style.headerSpacing else 10.dp
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .then(headerBgModifier)
                        .padding(style.headerPadding),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(headerSpacing),
                ) {
                    PanelLeadingDecoration(
                        badge = style.leadingBadge,
                        accentColor = accentColor,
                    )
                    if (icon != null) {
                        CompositionLocalProvider(LocalContentColor provides resolvedIconColor) {
                            icon()
                        }
                    }
                    if (title != null) {
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .focusRequester(focusRequester)
                                .linkpointFocusable()
                                .then(Modifier.semantics { heading() }),
                        ) {
                            CompositionLocalProvider(
                                LocalContentColor provides resolvedTitleColor,
                                LocalTextStyle provides style.titleStyle,
                            ) {
                                title()
                            }
                        }
                    } else {
                        Box(
                            modifier = Modifier
                                .focusRequester(focusRequester)
                                .linkpointFocusable(),
                        )
                    }
                }
                PanelDividerRule(style)
            } else {
                Box(
                    modifier = Modifier
                        .focusRequester(focusRequester)
                        .linkpointFocusable(),
                )
            }
        },
        modifier = modifier,
        accentColor = accentColor,
        shape = shape,
        containerColor = containerColor,
        contentColor = textContentColor,
        tonalElevation = tonalElevation,
        scrollableBody = scrollableBody,
        paneTitleText = paneTitleText,
        properties = properties,
        playTransitionSound = playTransitionSound,
        canDismiss = canDismiss,
        headerFocusRequester = headerFocusRequester,
        restoreFocusRequester = restoreFocusRequester,
        focusKey = focusKey,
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
        confirmButton = {
            Box(
                modifier = Modifier.defaultMinSize(minHeight = AccessibleControlsDefaults.MIN_CONTROL_ROW_HEIGHT),
                contentAlignment = Alignment.Center,
            ) {
                confirmButton()
            }
        },
        content = text?.let { bodyContent ->
            {
                CompositionLocalProvider(LocalTextStyle provides MaterialTheme.typography.bodyMedium) {
                    bodyContent()
                }
            }
        },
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
    val densityTokens = look.densityTokens
    val chipLabelHorizontalPadding = (densityTokens.menuItemHorizontalPadding - 10.dp).coerceAtLeast(0.dp)
    val chipLabelVerticalPadding = (densityTokens.controlVerticalPadding - 6.dp).coerceAtLeast(0.dp)
    val performUiAudio = rememberUiAudioPerformer()
    val resolvedShape = shape ?: look.chipShape
    val interactionSource = remember { MutableInteractionSource() }
    val sizedModifier = modifier
        .minimumInteractiveComponentSize()
        .linkpointFocusRingIndicator(interactionSource)
    val densityPaddedLabel: @Composable () -> Unit = {
        Box(
            modifier = Modifier.padding(
                horizontal = chipLabelHorizontalPadding,
                vertical = chipLabelVerticalPadding,
            ),
        ) {
            label()
        }
    }

    val cs = MaterialTheme.colorScheme
    val stateTokens = ThemedControlStateTokens.resolve(look, cs)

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
                label = densityPaddedLabel,
                modifier = sizedModifier,
                enabled = enabled,
                leadingIcon = leadingIcon,
                shape = resolvedShape,
                interactionSource = interactionSource,
                colors = resolveThemedFilterChipColors(
                    selected = selected,
                    look = look,
                    colorScheme = cs,
                    stateTokens = stateTokens,
                ),
                border = resolveThemedFilterChipBorder(
                    enabled = enabled,
                    selected = selected,
                    look = look,
                    colorScheme = cs,
                    stateTokens = stateTokens,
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
                label = densityPaddedLabel,
                modifier = sizedModifier,
                enabled = enabled,
                leadingIcon = leadingIcon,
                shape = resolvedShape,
                interactionSource = interactionSource,
                colors = resolveThemedAssistChipColors(
                    look = look,
                    colorScheme = cs,
                    stateTokens = stateTokens,
                ),
                border = resolveThemedAssistChipBorder(
                    enabled = enabled,
                    look = look,
                    colorScheme = cs,
                    stateTokens = stateTokens,
                ),
            )
        }
    }
}

@Composable
internal fun resolveThemedFilterChipColors(
    selected: Boolean,
    look: ResolvedLook,
    colorScheme: ColorScheme,
    stateTokens: ThemedControlStateTokens = ThemedControlStateTokens.resolve(look, colorScheme),
): SelectableChipColors {
    val disabledContentColor = if (selected) {
        stateTokens.chipDisabledSelectedContentColor
    } else {
        stateTokens.chipDisabledContentColor
    }
    return FilterChipDefaults.filterChipColors(
        containerColor = look.chipInactiveContainer,
        labelColor = look.chipInactiveContent,
        iconColor = look.chipInactiveContent,
        disabledContainerColor = stateTokens.chipDisabledContainerColor,
        disabledLabelColor = disabledContentColor,
        disabledLeadingIconColor = disabledContentColor,
        disabledTrailingIconColor = disabledContentColor,
        selectedContainerColor = look.chipActiveContainer,
        disabledSelectedContainerColor = stateTokens.chipDisabledSelectedContainerColor,
        selectedLabelColor = look.chipActiveContent,
        selectedLeadingIconColor = look.chipActiveContent,
    )
}

@Composable
internal fun resolveThemedFilterChipBorder(
    enabled: Boolean,
    selected: Boolean,
    look: ResolvedLook,
    colorScheme: ColorScheme,
    stateTokens: ThemedControlStateTokens = ThemedControlStateTokens.resolve(look, colorScheme),
): BorderStroke = FilterChipDefaults.filterChipBorder(
    enabled = enabled,
    selected = selected,
    borderColor = look.chipBorderColor,
    selectedBorderColor = look.chipActiveContainer,
    disabledBorderColor = stateTokens.chipDisabledBorderColor,
    disabledSelectedBorderColor = stateTokens.chipDisabledSelectedBorderColor,
    borderWidth = look.controlBorderWidth,
    selectedBorderWidth = look.controlBorderWidth,
)

@Composable
internal fun resolveThemedAssistChipColors(
    look: ResolvedLook,
    colorScheme: ColorScheme,
    stateTokens: ThemedControlStateTokens = ThemedControlStateTokens.resolve(look, colorScheme),
): ChipColors = AssistChipDefaults.assistChipColors(
    containerColor = look.chipInactiveContainer,
    labelColor = look.chipInactiveContent,
    leadingIconContentColor = look.chipInactiveContent,
    disabledContainerColor = stateTokens.chipDisabledContainerColor,
    disabledLabelColor = stateTokens.chipDisabledContentColor,
    disabledLeadingIconContentColor = stateTokens.chipDisabledContentColor,
)

@Composable
internal fun resolveThemedAssistChipBorder(
    enabled: Boolean,
    look: ResolvedLook,
    colorScheme: ColorScheme,
    stateTokens: ThemedControlStateTokens = ThemedControlStateTokens.resolve(look, colorScheme),
): BorderStroke = AssistChipDefaults.assistChipBorder(
    enabled = enabled,
    borderColor = look.chipBorderColor,
    disabledBorderColor = stateTokens.chipDisabledBorderColor,
    borderWidth = look.controlBorderWidth,
)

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
 * Standalone skin-native interactive checkbox wrapping [SkinCheckboxIndicator] with >= 48dp
 * touch target, haptics, and `Role.Checkbox` semantics for inline selection slots where a
 * full [ThemedCheckboxRow] is not applicable.
 */
@Composable
fun ThemedCheckbox(
    checked: Boolean,
    onCheckedChange: ((Boolean) -> Unit)?,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    if (onCheckedChange == null) {
        SkinCheckboxIndicator(checked = checked, enabled = enabled, modifier = modifier)
        return
    }
    val look = LocalLinkpointLook.current
    val view = LocalView.current
    val hapticsEnabled = LocalHapticsEnabled.current
    val performUiAudio = rememberUiAudioPerformer()
    CompositionLocalProvider(LocalFocusRingShape provides look.checkboxShape) {
        Box(
            modifier = modifier
                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                .toggleable(
                    value = checked,
                    enabled = enabled,
                    role = Role.Checkbox,
                    onValueChange = { next ->
                        LinkpointHaptics.performToggle(view, next, hapticsEnabled)
                        onCheckedChange(next)
                        LinkpointUiAudio.performToggle(performUiAudio, next)
                    },
                ),
            contentAlignment = Alignment.Center,
        ) {
            SkinCheckboxIndicator(checked = checked, enabled = enabled)
        }
    }
}

/**
 * Visual rule style for [ThemedHorizontalDivider] and [ThemedVerticalDivider].
 *
 * - [SINGLE]: Standard structural separator using the active pack's resolved `controlBorderWidth`
 *   (`1.dp` or `1.5.dp`) and WCAG-verified `headerDividerColor`.
 * - [DOUBLE_EDITORIAL]: Dual-rule editorial separator pairing a primary heavy rule with a
 *   secondary hairline rule (`0.5.dp`) separated by a `2.dp` gap, matching editorial headers.
 * - [SUBTLE]: Hairline-weight subtle divider preserving WCAG AA chrome contrast (`>= 3.0:1`)
 *   while stepping thickness down proportionally to the active pack's border weight.
 */
enum class ThemedDividerStyle {
    SINGLE,
    DOUBLE_EDITORIAL,
    SUBTLE,
}

@Immutable
internal data class ResolvedThemedDividerStyle(
    val color: Color,
    val thickness: Dp,
    val secondaryColor: Color,
    val secondaryThickness: Dp,
    val doubleRuleGap: Dp = 2.dp,
)

internal fun resolveThemedDividerStyle(
    look: ResolvedLook,
    style: ThemedDividerStyle = ThemedDividerStyle.SINGLE,
    surfaceColor: Color = look.cardSurface,
): ResolvedThemedDividerStyle {
    val bgRef = when {
        surfaceColor == Color.Transparent -> null
        surfaceColor.alpha < 1f -> ColorContrast.blend(look.panelSurface.copy(alpha = 1f), surfaceColor, surfaceColor.alpha)
        else -> surfaceColor
    }
    val verifiedColor = if (bgRef != null) {
        ColorContrast.ensureMinContrast(
            look.headerDividerColor,
            bgRef,
            ColorContrast.WCAG_AA_CHROME,
        )
    } else {
        look.headerDividerColor
    }
    val baseThickness = look.controlBorderWidth
    return when (style) {
        ThemedDividerStyle.SINGLE -> ResolvedThemedDividerStyle(
            color = verifiedColor,
            thickness = baseThickness,
            secondaryColor = verifiedColor,
            secondaryThickness = baseThickness,
        )

        ThemedDividerStyle.DOUBLE_EDITORIAL -> {
            val primaryColor = if (bgRef != null) {
                ColorContrast.ensureMinContrast(
                    look.cardContentColor,
                    bgRef,
                    ColorContrast.WCAG_AA_CHROME,
                )
            } else {
                look.cardContentColor
            }
            ResolvedThemedDividerStyle(
                color = primaryColor,
                thickness = (baseThickness * 1.5f).coerceAtLeast(1.5.dp),
                secondaryColor = verifiedColor,
                secondaryThickness = 0.5.dp,
                doubleRuleGap = 2.dp,
            )
        }

        ThemedDividerStyle.SUBTLE -> {
            val subtleThickness = (baseThickness * 0.5f).coerceAtLeast(0.5.dp)
            ResolvedThemedDividerStyle(
                color = verifiedColor,
                thickness = subtleThickness,
                secondaryColor = verifiedColor,
                secondaryThickness = subtleThickness,
            )
        }
    }
}

/**
 * Pack-tokenized horizontal divider driven by [LocalLinkpointLook] for border thickness
 * (`controlBorderWidth`, `1.dp` or `1.5.dp`) and WCAG-verified `headerDividerColor`,
 * supporting [ThemedDividerStyle.SINGLE], [ThemedDividerStyle.DOUBLE_EDITORIAL], and
 * [ThemedDividerStyle.SUBTLE] variants.
 */
@Composable
fun ThemedHorizontalDivider(
    modifier: Modifier = Modifier,
    thickness: Dp = Dp.Unspecified,
    color: Color = Color.Unspecified,
    style: ThemedDividerStyle = ThemedDividerStyle.SINGLE,
) {
    val resolvedStyle = resolveThemedDividerStyle(LocalLinkpointLook.current, style = style)
    val effectiveThickness = if (thickness != Dp.Unspecified) thickness else resolvedStyle.thickness
    val effectiveColor = if (color != Color.Unspecified) color else resolvedStyle.color
    when (style) {
        ThemedDividerStyle.DOUBLE_EDITORIAL -> {
            Column(modifier = modifier) {
                HorizontalDivider(
                    thickness = effectiveThickness,
                    color = effectiveColor,
                )
                Spacer(Modifier.height(resolvedStyle.doubleRuleGap))
                HorizontalDivider(
                    thickness = resolvedStyle.secondaryThickness,
                    color = resolvedStyle.secondaryColor,
                )
            }
        }

        ThemedDividerStyle.SINGLE,
        ThemedDividerStyle.SUBTLE,
        -> HorizontalDivider(
            modifier = modifier,
            thickness = effectiveThickness,
            color = effectiveColor,
        )
    }
}

/**
 * Pack-tokenized vertical divider driven by [LocalLinkpointLook] for border thickness
 * (`controlBorderWidth`, `1.dp` or `1.5.dp`) and WCAG-verified `headerDividerColor`,
 * supporting [ThemedDividerStyle.SINGLE], [ThemedDividerStyle.DOUBLE_EDITORIAL], and
 * [ThemedDividerStyle.SUBTLE] variants.
 */
@Composable
fun ThemedVerticalDivider(
    modifier: Modifier = Modifier,
    thickness: Dp = Dp.Unspecified,
    color: Color = Color.Unspecified,
    style: ThemedDividerStyle = ThemedDividerStyle.SINGLE,
) {
    val resolvedStyle = resolveThemedDividerStyle(LocalLinkpointLook.current, style = style)
    val effectiveThickness = if (thickness != Dp.Unspecified) thickness else resolvedStyle.thickness
    val effectiveColor = if (color != Color.Unspecified) color else resolvedStyle.color
    when (style) {
        ThemedDividerStyle.DOUBLE_EDITORIAL -> {
            Row(modifier = modifier) {
                VerticalDivider(
                    thickness = effectiveThickness,
                    color = effectiveColor,
                )
                Spacer(Modifier.width(resolvedStyle.doubleRuleGap))
                VerticalDivider(
                    thickness = resolvedStyle.secondaryThickness,
                    color = resolvedStyle.secondaryColor,
                )
            }
        }

        ThemedDividerStyle.SINGLE,
        ThemedDividerStyle.SUBTLE,
        -> VerticalDivider(
            modifier = modifier,
            thickness = effectiveThickness,
            color = effectiveColor,
        )
    }
}

@Immutable
internal data class ThemedTabRowStyle(
    val containerColor: Color,
    val contentColor: Color,
    val unselectedContentColor: Color,
    val dividerColor: Color,
    val dividerThickness: Dp,
    val indicatorShape: Shape,
)

internal fun resolveThemedTabRowStyle(look: ResolvedLook): ThemedTabRowStyle {
    val containerColor = look.sectionSurface
    val contentColor = ColorContrast.ensureMinContrast(
        look.textButtonContent,
        containerColor,
        ColorContrast.WCAG_AA_TEXT,
    )
    val unselectedContentColor = ColorContrast.ensureMinContrast(
        look.segInactiveContent,
        containerColor,
        ColorContrast.WCAG_AA_TEXT,
    )
    val dividerStyle = resolveThemedDividerStyle(
        look = look,
        style = ThemedDividerStyle.SINGLE,
        surfaceColor = containerColor,
    )
    return ThemedTabRowStyle(
        containerColor = containerColor,
        contentColor = contentColor,
        unselectedContentColor = unselectedContentColor,
        dividerColor = dividerStyle.color,
        dividerThickness = dividerStyle.thickness,
        indicatorShape = look.navIndicatorShape,
    )
}

/**
 * Themed primary tab row driven by [LocalLinkpointLook] for default container color,
 * WCAG-verified content color, divider color, and indicator shape (`navIndicatorShape`).
 * Screen files use this instead of raw Material 3 `PrimaryTabRow` so tab chrome stays
 * behind the themed-control boundary (`LookTokenAndControlContractTest`).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ThemedTabRow(
    selectedTabIndex: Int,
    modifier: Modifier = Modifier,
    containerColor: Color = resolveThemedTabRowStyle(LocalLinkpointLook.current).containerColor,
    contentColor: Color = resolveThemedTabRowStyle(LocalLinkpointLook.current).contentColor,
    dividerColor: Color = resolveThemedTabRowStyle(LocalLinkpointLook.current).dividerColor,
    indicatorShape: Shape = LocalLinkpointLook.current.navIndicatorShape,
    scrollable: Boolean = false,
    tabs: @Composable () -> Unit,
) {
    val tabRowStyle = resolveThemedTabRowStyle(LocalLinkpointLook.current)
    if (scrollable) {
        PrimaryScrollableTabRow(
            selectedTabIndex = selectedTabIndex,
            modifier = modifier,
            containerColor = containerColor,
            contentColor = contentColor,
            edgePadding = 0.dp,
            indicator = {
                TabRowDefaults.PrimaryIndicator(
                    modifier = Modifier.tabIndicatorOffset(selectedTabIndex, matchContentSize = true),
                    width = Dp.Unspecified,
                    color = contentColor,
                    shape = indicatorShape,
                )
            },
            divider = {
                ThemedHorizontalDivider(
                    thickness = tabRowStyle.dividerThickness,
                    color = dividerColor,
                )
            },
            tabs = tabs,
        )
    } else {
        PrimaryTabRow(
            selectedTabIndex = selectedTabIndex,
            modifier = modifier,
            containerColor = containerColor,
            contentColor = contentColor,
            indicator = {
                TabRowDefaults.PrimaryIndicator(
                    modifier = Modifier.tabIndicatorOffset(selectedTabIndex, matchContentSize = true),
                    width = Dp.Unspecified,
                    color = contentColor,
                    shape = indicatorShape,
                )
            },
            divider = {
                ThemedHorizontalDivider(
                    thickness = tabRowStyle.dividerThickness,
                    color = dividerColor,
                )
            },
            tabs = tabs,
        )
    }
}

/**
 * Look-driven wrapper around Material 3 [Tab] applying [LocalLinkpointLook] selection colors,
 * typography emphasis, focus ring shape (`navIndicatorShape`), the `48.dp` minimum
 * touch-target floor, and [UiInteractionSound.TAB_SWITCH] interaction audio on unselected taps.
 */
@Composable
fun ThemedTab(
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    text: (@Composable () -> Unit)? = null,
    icon: (@Composable () -> Unit)? = null,
    selectedContentColor: Color = resolveThemedTabRowStyle(LocalLinkpointLook.current).contentColor,
    unselectedContentColor: Color = resolveThemedTabRowStyle(LocalLinkpointLook.current).unselectedContentColor,
    interactionSource: MutableInteractionSource? = null,
    sound: UiInteractionSound? = UiInteractionSound.TAB_SWITCH,
) {
    val look = LocalLinkpointLook.current
    val performUiAudio = LocalUiAudioFeedback.current
    val baseLabelStyle = MaterialTheme.typography.labelLarge
    val resolvedInteractionSource = interactionSource ?: remember { MutableInteractionSource() }
    val styledText: (@Composable () -> Unit)? = text?.let { content ->
        {
            val tabTextStyle = baseLabelStyle.copy(
                fontWeight = if (selected) FontWeight.Bold else baseLabelStyle.fontWeight,
            )
            CompositionLocalProvider(LocalTextStyle provides tabTextStyle) {
                content()
            }
        }
    }
    CompositionLocalProvider(LocalFocusRingShape provides look.navIndicatorShape) {
        Tab(
            selected = selected,
            onClick = {
                if (!selected && sound != null) {
                    performUiAudio(sound)
                }
                onClick()
            },
            modifier = modifier
                .defaultMinSize(minHeight = look.densityTokens.minTouchTarget)
                .linkpointFocusRingIndicator(resolvedInteractionSource, shape = look.navIndicatorShape)
                .themedEnabledState(enabled),
            enabled = enabled,
            text = styledText,
            icon = icon,
            selectedContentColor = selectedContentColor,
            unselectedContentColor = unselectedContentColor,
            interactionSource = resolvedInteractionSource,
        )
    }
}

internal data class ThemedSurfaceBackdropPolicy(
    val useShaderBackdrop: Boolean,
    val surfaceColor: Color,
    val surfaceBorder: BorderStroke?,
    val tonalElevation: Dp,
    val shadowElevation: Dp,
    val frostedRimBorderColor: Color,
)

internal typealias ThemedCardSurfacePolicy = ThemedSurfaceBackdropPolicy

/**
 * Pure, Android-framework-free shader-backdrop policy shared by [ThemedCard], [ThemedSurface],
 * [ThemedDropdownMenu], and [ThemedExposedDropdownMenu].
 *
 * When a `FROSTED` or `GLOSS` shader owns the container fill:
 * - sets [ThemedSurfaceBackdropPolicy.surfaceColor] to [Color.Transparent]
 * - zeroes [ThemedSurfaceBackdropPolicy.tonalElevation] and [ThemedSurfaceBackdropPolicy.shadowElevation]
 * - omits the default container border while preserving any explicit [callerBorder]
 *
 * When glass effects are disabled on a `FROSTED` surface, forces an opaque fallback surface color.
 * Always computes a WCAG 2.2 AA (`>= 3.0:1`) [ThemedSurfaceBackdropPolicy.frostedRimBorderColor].
 */
internal fun resolveThemedSurfaceBackdropPolicy(
    surfaceTreatment: SurfaceTreatment,
    colorScheme: ColorScheme,
    glassEnabled: Boolean,
    resolvedContainerColor: Color,
    defaultBorder: BorderStroke?,
    callerBorder: BorderStroke? = null,
    useDefaultBorder: Boolean = true,
    tonalElevation: Dp = 0.dp,
    shadowElevation: Dp = 0.dp,
    minBackdropAlpha: Float = 0f,
): ThemedSurfaceBackdropPolicy {
    val eligibleForBackdrop = resolvedContainerColor != Color.Transparent &&
        resolvedContainerColor.alpha >= minBackdropAlpha
    val resolvedBorder = callerBorder ?: if (useDefaultBorder) defaultBorder else null
    val useShaderBackdrop = eligibleForBackdrop &&
        glassEnabled &&
        surfaceTreatment.usesShaderBackdrop()
    val surfaceColor = when {
        useShaderBackdrop -> Color.Transparent

        surfaceTreatment == SurfaceTreatment.FROSTED && !glassEnabled && eligibleForBackdrop ->
            resolvedContainerColor.copy(alpha = 1f)

        else -> resolvedContainerColor
    }
    val surfaceBorder = if (useShaderBackdrop) callerBorder else resolvedBorder
    val contrastRef = if (resolvedContainerColor == Color.Transparent) {
        colorScheme.surface
    } else {
        resolvedContainerColor.copy(alpha = 1f)
    }
    val frostedRimBorderColor = ColorContrast.ensureMinContrast(
        fg = colorScheme.outlineVariant,
        bg = contrastRef,
        minRatio = ColorContrast.WCAG_AA_CHROME,
    )
    return ThemedSurfaceBackdropPolicy(
        useShaderBackdrop = useShaderBackdrop,
        surfaceColor = surfaceColor,
        surfaceBorder = surfaceBorder,
        tonalElevation = if (useShaderBackdrop) 0.dp else tonalElevation,
        shadowElevation = if (useShaderBackdrop) 0.dp else shadowElevation,
        frostedRimBorderColor = frostedRimBorderColor,
    )
}

internal fun resolveThemedCardSurfacePolicy(
    look: ResolvedLook,
    colorScheme: ColorScheme,
    glassEnabled: Boolean,
    containerColor: Color? = null,
    border: BorderStroke? = null,
    useDefaultBorder: Boolean = true,
    tonalElevation: Dp? = null,
    shadowElevation: Dp? = null,
): ThemedCardSurfacePolicy = resolveThemedSurfaceBackdropPolicy(
    surfaceTreatment = look.surfaceTreatment,
    colorScheme = colorScheme,
    glassEnabled = glassEnabled,
    resolvedContainerColor = containerColor ?: look.cardSurface,
    defaultBorder = look.cardBorder,
    callerBorder = border,
    useDefaultBorder = useDefaultBorder,
    tonalElevation = tonalElevation ?: look.cardElevation,
    shadowElevation = shadowElevation ?: look.cardElevation,
)

internal fun resolveThemedSurfacePolicy(
    look: ResolvedLook,
    colorScheme: ColorScheme,
    glassEnabled: Boolean,
    role: ThemedSurfaceRole = ThemedSurfaceRole.CARD,
    shape: Shape? = null,
    containerColor: Color? = null,
    contentColor: Color? = null,
    border: BorderStroke? = null,
    useDefaultBorder: Boolean = true,
    tonalElevation: Dp? = null,
    shadowElevation: Dp? = null,
): Pair<ThemedSurfaceStyle, ThemedSurfaceBackdropPolicy> {
    val style = resolveThemedSurfaceStyle(
        look = look,
        colorScheme = colorScheme,
        role = role,
        shape = shape,
        containerColor = containerColor,
        contentColor = contentColor,
        border = border,
        useDefaultBorder = useDefaultBorder,
        elevation = tonalElevation ?: shadowElevation,
    )
    val defaultBorder = when (role) {
        ThemedSurfaceRole.PANEL -> look.panelBorder
        ThemedSurfaceRole.CARD, ThemedSurfaceRole.TILE, ThemedSurfaceRole.BADGE -> look.cardBorder
    }
    val resolvedShadowElevation = resolveThemedSurfaceShadowElevation(
        look = look,
        styleElevation = style.elevation,
        shadowElevation = shadowElevation,
        useShaderBackdrop = false,
    )
    val policy = resolveThemedSurfaceBackdropPolicy(
        surfaceTreatment = look.surfaceTreatment,
        colorScheme = colorScheme,
        glassEnabled = glassEnabled,
        resolvedContainerColor = style.containerColor,
        defaultBorder = defaultBorder,
        callerBorder = border,
        useDefaultBorder = useDefaultBorder,
        tonalElevation = tonalElevation ?: style.elevation,
        shadowElevation = resolvedShadowElevation,
        minBackdropAlpha = 0.7f,
    )
    return style to policy
}

/**
 * Semantic container role for [ThemedSurface], mapping to [ResolvedLook] shape, surface color,
 * border, and elevation tokens without imposing `ColumnScope` or card accent bars.
 */
enum class ThemedSurfaceRole {
    CARD,
    TILE,
    BADGE,
    PANEL,
}

@Immutable
internal data class ThemedSurfaceStyle(
    val shape: Shape,
    val containerColor: Color,
    val contentColor: Color,
    val border: BorderStroke?,
    val elevation: Dp,
)

internal fun resolveThemedSurfaceStyle(
    look: ResolvedLook,
    colorScheme: ColorScheme,
    role: ThemedSurfaceRole = ThemedSurfaceRole.CARD,
    shape: Shape? = null,
    containerColor: Color? = null,
    contentColor: Color? = null,
    border: BorderStroke? = null,
    useDefaultBorder: Boolean = true,
    elevation: Dp? = null,
): ThemedSurfaceStyle {
    val resolvedShape = shape ?: when (role) {
        ThemedSurfaceRole.CARD -> look.cardShape
        ThemedSurfaceRole.TILE -> look.tileShape
        ThemedSurfaceRole.BADGE -> look.badgeShape
        ThemedSurfaceRole.PANEL -> look.panelShape
    }
    val resolvedContainer = containerColor ?: when (role) {
        ThemedSurfaceRole.CARD -> look.cardSurface
        ThemedSurfaceRole.TILE -> look.tileSurface
        ThemedSurfaceRole.BADGE -> look.sectionSurface
        ThemedSurfaceRole.PANEL -> look.panelSurface
    }
    val contrastBg = when {
        resolvedContainer == Color.Transparent -> colorScheme.surface
        resolvedContainer.alpha < 1f -> resolvedContainer.compositeOver(colorScheme.surface)
        else -> resolvedContainer
    }
    val resolvedContent = contentColor ?: if (containerColor == null && role == ThemedSurfaceRole.CARD) {
        look.cardContentColor
    } else {
        ColorContrast.ensureMinContrast(
            colorScheme.onSurface,
            contrastBg,
            ColorContrast.WCAG_AA_TEXT,
        )
    }
    val defaultBorder = when (role) {
        ThemedSurfaceRole.PANEL -> look.panelBorder
        ThemedSurfaceRole.CARD, ThemedSurfaceRole.TILE, ThemedSurfaceRole.BADGE -> look.cardBorder
    }
    val resolvedBorder = border ?: if (useDefaultBorder) defaultBorder else null
    val resolvedElevation = elevation ?: when (role) {
        ThemedSurfaceRole.CARD, ThemedSurfaceRole.PANEL -> look.cardElevation

        ThemedSurfaceRole.TILE -> if (
            look.surfaceTreatment == SurfaceTreatment.FROSTED ||
            look.surfaceTreatment == SurfaceTreatment.GLOSS
        ) {
            look.cardElevation
        } else {
            0.dp
        }

        ThemedSurfaceRole.BADGE -> 0.dp
    }
    return ThemedSurfaceStyle(
        shape = resolvedShape,
        containerColor = resolvedContainer,
        contentColor = resolvedContent,
        border = resolvedBorder,
        elevation = resolvedElevation,
    )
}

private fun Modifier.themedSurfaceTreatment(
    surfaceTreatment: SurfaceTreatment,
    resolvedContainer: Color,
    isLight: Boolean,
    colorScheme: ColorScheme,
    cornerRadius: Dp,
    bevelThickness: Dp,
    glassEnabled: Boolean,
    useShaderBackdrop: Boolean,
    frostedRimBorderColor: Color = colorScheme.outlineVariant,
): Modifier {
    val highlightColor = if (isLight) colorScheme.surfaceContainerLowest else colorScheme.onSurface
    val shadowColor = colorScheme.scrim
    return when {
        resolvedContainer == Color.Transparent -> this

        surfaceTreatment == SurfaceTreatment.BEVEL ->
            drawBehind {
                drawRect(
                    brush = Brush.verticalGradient(
                        colorStops = arrayOf(
                            0.0f to highlightColor.copy(alpha = if (isLight) 0.16f else 0.08f),
                            0.5f to Color.Transparent,
                            1.0f to shadowColor.copy(alpha = 0.09f),
                        ),
                    ),
                )
            }
                .bevel3DFrame(
                    raised = true,
                    thickness = bevelThickness,
                )

        surfaceTreatment == SurfaceTreatment.GLOSS && useShaderBackdrop && glassEnabled -> frutigerAeroGloss(
            base = resolvedContainer,
            accent = colorScheme.primary,
            highlight = highlightColor,
            cornerRadius = cornerRadius,
            glassEnabled = true,
        )

        surfaceTreatment == SurfaceTreatment.GLOSS -> drawBehind {
            val sheenHeight = size.height * 0.48f
            drawRect(
                brush = Brush.verticalGradient(
                    colorStops = arrayOf(
                        0.0f to highlightColor.copy(alpha = if (isLight) 0.20f else 0.11f),
                        0.85f to highlightColor.copy(alpha = if (isLight) 0.05f else 0.02f),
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
                color = highlightColor.copy(alpha = if (isLight) 0.42f else 0.22f),
                topLeft = Offset.Zero,
                size = Size(size.width, edgePx),
            )
        }

        surfaceTreatment == SurfaceTreatment.FROSTED && useShaderBackdrop && glassEnabled -> liquidGlassSurface(
            tint = resolvedContainer.copy(alpha = 0.82f),
            accent = colorScheme.primary,
            highlight = highlightColor,
            cornerRadius = cornerRadius,
            isLight = isLight,
            refractionStrength = 0.85f,
            glassEnabled = true,
            borderColor = frostedRimBorderColor,
        )

        surfaceTreatment == SurfaceTreatment.FROSTED -> drawBehind {
            val edgePx = 1.dp.toPx()
            drawRect(
                color = highlightColor.copy(alpha = 0.16f),
                topLeft = Offset.Zero,
                size = Size(size.width, edgePx),
            )
        }

        else -> this
    }
}

internal fun resolveThemedSurfaceShadowElevation(
    look: ResolvedLook,
    styleElevation: Dp,
    shadowElevation: Dp?,
    useShaderBackdrop: Boolean,
): Dp = when {
    useShaderBackdrop -> 0.dp
    look.shadowPolicy == ShadowPolicy.NONE -> 0.dp
    else -> shadowElevation ?: styleElevation
}

/**
 * Lightweight look-driven container primitive backed by [LocalLinkpointLook].
 *
 * Applies the active layout pack's semantic shape ([ThemedSurfaceRole]), default border,
 * elevation, WCAG-checked content color, and [SurfaceTreatment] (`BEVEL`, `GLOSS`, `FROSTED`)
 * without forcing `ColumnScope`, `fillMaxWidth()`, or card accent bars.
 */
@Composable
fun ThemedSurface(
    modifier: Modifier = Modifier,
    role: ThemedSurfaceRole = ThemedSurfaceRole.CARD,
    shape: Shape? = null,
    containerColor: Color? = null,
    contentColor: Color? = null,
    border: BorderStroke? = null,
    useDefaultBorder: Boolean = true,
    tonalElevation: Dp? = null,
    shadowElevation: Dp? = null,
    contentPadding: PaddingValues = PaddingValues(0.dp),
    content: @Composable () -> Unit,
) {
    val look = LocalLinkpointLook.current
    val layout = LocalLinkpointLayout.current
    val lp = LocalLinkpoint.current
    val cs = MaterialTheme.colorScheme
    val glassEnabled = LocalGlassEffectsEnabled.current
    val (style, surfacePolicy) = resolveThemedSurfacePolicy(
        look = look,
        colorScheme = cs,
        glassEnabled = glassEnabled,
        role = role,
        shape = shape,
        containerColor = containerColor,
        contentColor = contentColor,
        border = border,
        useDefaultBorder = useDefaultBorder,
        tonalElevation = tonalElevation,
        shadowElevation = shadowElevation,
    )
    val cornerRadius = when (role) {
        ThemedSurfaceRole.BADGE -> layout.cornerSmall
        ThemedSurfaceRole.PANEL -> layout.cornerLarge
        ThemedSurfaceRole.CARD, ThemedSurfaceRole.TILE -> layout.cornerMedium
    }
    val bevelThickness = if (LookResolver.isSharpBevel(layout) || layout.navChrome == NavChrome.WINAMP_CLASSIC) {
        2.dp
    } else {
        1.5.dp
    }

    Surface(
        modifier = modifier,
        shape = style.shape,
        color = surfacePolicy.surfaceColor,
        contentColor = style.contentColor,
        tonalElevation = surfacePolicy.tonalElevation,
        shadowElevation = surfacePolicy.shadowElevation,
        border = surfacePolicy.surfaceBorder,
    ) {
        Box(
            modifier = Modifier
                .themedSurfaceTreatment(
                    surfaceTreatment = look.surfaceTreatment,
                    resolvedContainer = style.containerColor,
                    isLight = lp.isLight,
                    colorScheme = cs,
                    cornerRadius = cornerRadius,
                    bevelThickness = bevelThickness,
                    glassEnabled = glassEnabled,
                    useShaderBackdrop = surfacePolicy.useShaderBackdrop,
                    frostedRimBorderColor = surfacePolicy.frostedRimBorderColor,
                )
                .padding(contentPadding),
            propagateMinConstraints = true,
        ) {
            content()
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
    contentPadding: PaddingValues? = null,
    playInteractionSound: Boolean = true,
    content: @Composable ColumnScope.() -> Unit,
) {
    val look = LocalLinkpointLook.current
    val resolvedContentPadding = contentPadding ?: look.densityTokens.cardContentPadding
    val layout = LocalLinkpointLayout.current
    val lp = LocalLinkpoint.current
    val cs = MaterialTheme.colorScheme
    val glassEnabled = LocalGlassEffectsEnabled.current
    val resolvedShape = shape ?: look.cardShape
    val resolvedContainer = containerColor ?: look.cardSurface
    val resolvedContent = contentColor ?: look.cardContentColor
    val surfacePolicy = resolveThemedCardSurfacePolicy(
        look = look,
        colorScheme = cs,
        glassEnabled = glassEnabled,
        containerColor = containerColor,
        border = border,
        useDefaultBorder = useDefaultBorder,
        tonalElevation = tonalElevation,
        shadowElevation = shadowElevation,
    )
    val accentWidth = look.cardAccentBarWidth
    val resolvedAccentColor = accentBarColor ?: look.cardAccentBarColor
    val topRuleWidth = look.cardTopRuleWidth
    val bottomRuleWidth = look.cardBottomRuleWidth
    val ruleColor = look.headerDividerColor
    val bevelThickness = if (LookResolver.isSharpBevel(layout) || layout.navChrome == NavChrome.WINAMP_CLASSIC) {
        2.dp
    } else {
        1.5.dp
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

    val body: @Composable () -> Unit = {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .themedSurfaceTreatment(
                    surfaceTreatment = look.surfaceTreatment,
                    resolvedContainer = resolvedContainer,
                    isLight = lp.isLight,
                    colorScheme = cs,
                    cornerRadius = layout.cornerMedium,
                    bevelThickness = bevelThickness,
                    glassEnabled = glassEnabled,
                    useShaderBackdrop = surfacePolicy.useShaderBackdrop,
                    frostedRimBorderColor = surfacePolicy.frostedRimBorderColor,
                )
                .then(decorationModifier)
                .padding(start = accentWidth)
                .padding(resolvedContentPadding),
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
                color = surfacePolicy.surfaceColor,
                contentColor = resolvedContent,
                tonalElevation = surfacePolicy.tonalElevation,
                shadowElevation = surfacePolicy.shadowElevation,
                border = surfacePolicy.surfaceBorder,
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
            color = surfacePolicy.surfaceColor,
            contentColor = resolvedContent,
            tonalElevation = surfacePolicy.tonalElevation,
            shadowElevation = surfacePolicy.shadowElevation,
            border = surfacePolicy.surfaceBorder,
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
 * Resolves the effective maximum content width for a responsive screen container by taking the
 * smaller of [maxWidth] and the active layout pack's reading [lookMeasure] (such as Press's
 * `520.dp`) whenever both are specified.
 */
fun effectiveResponsiveMaxWidth(
    maxWidth: Dp,
    lookMeasure: Dp?,
): Dp = when {
    lookMeasure != null && maxWidth != Dp.Unspecified -> minOf(maxWidth, lookMeasure)
    lookMeasure != null -> lookMeasure
    else -> maxWidth
}

/**
 * Shared responsive screen container that centers its child on wide viewports and applies
 * `Modifier.widthIn(max = effectiveMaxWidth)` BEFORE `fillMaxWidth()`, honoring both the screen's
 * [maxWidth] cap and `LocalLinkpointLook.current.measure` (e.g. Press `520.dp`).
 */
@Composable
fun ResponsiveScreenContainer(
    modifier: Modifier = Modifier,
    maxWidth: Dp = 760.dp,
    fillMaxHeight: Boolean = true,
    contentPadding: PaddingValues? = null,
    recessed: Boolean = false,
    highlighted: Boolean = false,
    contentModifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit,
) {
    val look = LocalLinkpointLook.current
    val resolvedContentPadding = contentPadding ?: look.densityTokens.screenContentPadding
    val effectiveMaxWidth = effectiveResponsiveMaxWidth(maxWidth = maxWidth, lookMeasure = look.measure)
    val backdropModifier = when {
        highlighted -> Modifier.background(look.highlightedSurface)
        recessed -> Modifier.background(look.recessedSurface)
        else -> Modifier
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .then(if (fillMaxHeight) Modifier.fillMaxHeight() else Modifier)
            .then(backdropModifier),
        contentAlignment = Alignment.TopCenter,
    ) {
        Box(
            modifier = Modifier
                .then(if (effectiveMaxWidth != Dp.Unspecified) Modifier.widthIn(max = effectiveMaxWidth) else Modifier)
                .fillMaxWidth()
                .then(if (fillMaxHeight) Modifier.fillMaxHeight() else Modifier)
                .padding(resolvedContentPadding)
                .then(contentModifier),
            content = content,
        )
    }
}

/**
 * Lazy-list counterpart to [ResponsiveScreenContainer] that centers a [LazyColumn] and enforces
 * `Modifier.widthIn(max = effectiveMaxWidth)` BEFORE `fillMaxWidth()`, honoring
 * `LocalLinkpointLook.current.measure`.
 */
@Composable
fun ResponsiveLazyColumn(
    modifier: Modifier = Modifier,
    listModifier: Modifier = Modifier,
    maxWidth: Dp = 760.dp,
    state: LazyListState = rememberLazyListState(),
    contentPadding: PaddingValues? = null,
    verticalArrangement: Arrangement.Vertical? = null,
    horizontalAlignment: Alignment.Horizontal = Alignment.Start,
    recessed: Boolean = false,
    highlighted: Boolean = false,
    content: LazyListScope.() -> Unit,
) {
    val look = LocalLinkpointLook.current
    val densityTokens = look.densityTokens
    val resolvedContentPadding = contentPadding ?: densityTokens.screenContentPadding
    val resolvedVerticalArrangement = verticalArrangement ?: Arrangement.spacedBy(densityTokens.listSpacing)
    val effectiveMaxWidth = effectiveResponsiveMaxWidth(maxWidth = maxWidth, lookMeasure = look.measure)
    val backdropModifier = when {
        highlighted -> Modifier.background(look.highlightedSurface)
        recessed -> Modifier.background(look.recessedSurface)
        else -> Modifier
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .fillMaxHeight()
            .then(backdropModifier),
        contentAlignment = Alignment.TopCenter,
    ) {
        LazyColumn(
            modifier = Modifier
                .then(if (effectiveMaxWidth != Dp.Unspecified) Modifier.widthIn(max = effectiveMaxWidth) else Modifier)
                .fillMaxWidth()
                .fillMaxHeight()
                .then(listModifier),
            state = state,
            contentPadding = resolvedContentPadding,
            verticalArrangement = resolvedVerticalArrangement,
            horizontalAlignment = horizontalAlignment,
            content = content,
        )
    }
}

/**
 * Focus-ring-aware wrapper around Material 3 [IconButton] and [IconToggleButton].
 *
 * Material 3 [IconButton] manages its own ripple indication internally and ignores
 * `LocalIndication`. This wrapper wires a shared [MutableInteractionSource] into both the
 * underlying button and [Modifier.linkpointFocusRingIndicator] using
 * [LocalLinkpointLook.current.buttonShape] while enforcing a >= 48.dp touch target
 * (WCAG 2.2 SC 2.4.7, 1.4.11, 2.4.13, 2.5.8).
 *
 * When [checked] is non-null, delegates to Material 3 [IconToggleButton] so Android Accessibility
 * exposes `ToggleableState` (WCAG 2.2 SC 4.1.2). When [activeContainer] is true, renders a tonal
 * container fill and 1.dp outline border so active state does not rely on icon tint color alone
 * (WCAG 2.2 SC 1.4.1).
 */
internal data class ThemedIconButtonContainerStyle(
    val shape: Shape,
    val containerColor: Color,
    val contentColor: Color,
    val borderColor: Color?,
)

internal fun resolveThemedIconButtonContainerStyle(
    look: ResolvedLook,
    enabled: Boolean,
    activeContainer: Boolean,
    baseColors: IconButtonColors,
    defaultColors: IconButtonColors,
    hasCustomColors: Boolean,
    secondaryContainer: Color,
    onSecondaryContainer: Color,
    primary: Color,
): ThemedIconButtonContainerStyle {
    val usesActiveFallbackContainer = activeContainer && baseColors.containerColor == Color.Transparent
    val activeContainerColor = if (usesActiveFallbackContainer) {
        secondaryContainer
    } else {
        baseColors.containerColor
    }
    val usesCustomContentColor = hasCustomColors && baseColors.contentColor != defaultColors.contentColor
    val activeContentColor = if (usesActiveFallbackContainer && !usesCustomContentColor) {
        onSecondaryContainer
    } else {
        baseColors.contentColor
    }
    val effectiveContainerColor = if (enabled) {
        activeContainerColor
    } else if (usesActiveFallbackContainer) {
        activeContainerColor.copy(alpha = 0.38f)
    } else {
        baseColors.disabledContainerColor
    }
    val borderColor = if (activeContainer) {
        if (enabled) primary else primary.copy(alpha = 0.38f)
    } else {
        null
    }
    return ThemedIconButtonContainerStyle(
        shape = look.buttonShape,
        containerColor = effectiveContainerColor,
        contentColor = activeContentColor,
        borderColor = borderColor,
    )
}

@Composable
fun ThemedIconButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    colors: IconButtonColors? = null,
    interactionSource: MutableInteractionSource? = null,
    playInteractionSound: Boolean = true,
    checked: Boolean? = null,
    stateDescription: String? = null,
    activeContainer: Boolean = checked == true,
    content: @Composable () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val look = LocalLinkpointLook.current
    val performUiAudio = rememberUiAudioPerformer()
    val resolvedInteractionSource = interactionSource ?: remember { MutableInteractionSource() }
    val defaultColors = IconButtonDefaults.iconButtonColors()
    val baseColors = colors ?: defaultColors
    val containerStyle = resolveThemedIconButtonContainerStyle(
        look = look,
        enabled = enabled,
        activeContainer = activeContainer,
        baseColors = baseColors,
        defaultColors = defaultColors,
        hasCustomColors = colors != null,
        secondaryContainer = cs.secondaryContainer,
        onSecondaryContainer = cs.onSecondaryContainer,
        primary = cs.primary,
    )
    val buttonShape = containerStyle.shape
    val sizedModifier = modifier
        .then(
            if (stateDescription != null) {
                Modifier.semantics { this.stateDescription = stateDescription }
            } else {
                Modifier
            },
        )
        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
        .minimumInteractiveComponentSize()
        .linkpointFocusRingIndicator(resolvedInteractionSource, shape = buttonShape)
        .then(
            if (containerStyle.containerColor != Color.Transparent) {
                Modifier
                    .clip(buttonShape)
                    .background(containerStyle.containerColor, buttonShape)
            } else {
                Modifier
            },
        )
        .then(
            if (containerStyle.borderColor != null) {
                Modifier.border(
                    1.dp,
                    containerStyle.borderColor,
                    buttonShape,
                )
            } else {
                Modifier
            },
        )

    CompositionLocalProvider(LocalFocusRingShape provides buttonShape) {
        if (checked != null) {
            IconToggleButton(
                checked = checked,
                onCheckedChange = {
                    if (playInteractionSound) {
                        performUiAudio(UiInteractionSound.BUTTON_TAP)
                    }
                    onClick()
                },
                modifier = sizedModifier,
                enabled = enabled,
                colors = IconButtonDefaults.iconToggleButtonColors(
                    containerColor = Color.Transparent,
                    contentColor = containerStyle.contentColor,
                    disabledContainerColor = Color.Transparent,
                    disabledContentColor = baseColors.disabledContentColor,
                    checkedContainerColor = Color.Transparent,
                    checkedContentColor = containerStyle.contentColor,
                ),
                interactionSource = resolvedInteractionSource,
                content = content,
            )
        } else {
            IconButton(
                onClick = {
                    if (playInteractionSound) {
                        performUiAudio(UiInteractionSound.BUTTON_TAP)
                    }
                    onClick()
                },
                modifier = sizedModifier,
                enabled = enabled,
                colors = baseColors.copy(
                    containerColor = Color.Transparent,
                    contentColor = containerStyle.contentColor,
                    disabledContainerColor = Color.Transparent,
                ),
                interactionSource = resolvedInteractionSource,
                content = content,
            )
        }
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
 * Resolved container tokens applied by [ThemedDropdownMenu] and [ThemedExposedDropdownMenu].
 *
 * Consumes WCAG 2.2 AA contrast-verified [ResolvedLook] panel tokens so popup menus match
 * sharp, beveled, framed, tonal, and translucent layout packs instead of default Material 3 chrome.
 */
private val DEFAULT_ELEVATED_DROPDOWN_SHADOW = 4.dp

internal data class ThemedDropdownContainerStyle(
    val shape: Shape,
    val containerColor: Color,
    val tonalElevation: Dp,
    val shadowElevation: Dp,
    val border: BorderStroke?,
    val surfaceTreatment: SurfaceTreatment = SurfaceTreatment.STANDARD,
    val showCrtBrackets: Boolean = false,
)

internal fun resolveThemedDropdownContainerStyle(look: ResolvedLook): ThemedDropdownContainerStyle {
    val shadowElevation = if (look.elevatedChrome) {
        if (look.cardElevation > 0.dp) look.cardElevation else DEFAULT_ELEVATED_DROPDOWN_SHADOW
    } else {
        0.dp
    }
    val border = look.panelBorder ?: if (look.look.card == CardStyle.CAP) {
        val rawBorderColor = if (look.cardAccentBarColor != Color.Transparent) {
            look.cardAccentBarColor
        } else {
            look.outlinedButtonBorder
        }
        val contrastBorderColor = ColorContrast.ensureMinContrast(
            rawBorderColor,
            look.panelSurface,
            ColorContrast.WCAG_AA_CHROME,
        )
        BorderStroke(1.dp, contrastBorderColor)
    } else {
        null
    }
    return ThemedDropdownContainerStyle(
        shape = look.panelShape,
        containerColor = look.panelSurface,
        tonalElevation = 0.dp,
        shadowElevation = shadowElevation,
        border = border,
        surfaceTreatment = look.surfaceTreatment,
        showCrtBrackets = look.look.card == CardStyle.CRT,
    )
}

internal fun resolveThemedDropdownSurfacePolicy(
    look: ResolvedLook,
    colorScheme: ColorScheme,
    glassEnabled: Boolean,
    containerColor: Color = look.panelSurface,
    tonalElevation: Dp = 0.dp,
    shadowElevation: Dp? = null,
    border: BorderStroke? = null,
    useDefaultBorder: Boolean = border == null,
): Pair<ThemedDropdownContainerStyle, ThemedSurfaceBackdropPolicy> {
    val style = resolveThemedDropdownContainerStyle(look)
    val policy = resolveThemedSurfaceBackdropPolicy(
        surfaceTreatment = style.surfaceTreatment,
        colorScheme = colorScheme,
        glassEnabled = glassEnabled,
        resolvedContainerColor = containerColor,
        defaultBorder = style.border,
        callerBorder = border,
        useDefaultBorder = useDefaultBorder,
        tonalElevation = tonalElevation,
        shadowElevation = shadowElevation ?: style.shadowElevation,
    )
    return style to policy
}

@Composable
private fun Modifier.themedDropdownSurfaceTreatment(
    style: ThemedDropdownContainerStyle,
    containerColor: Color,
    surfacePolicy: ThemedSurfaceBackdropPolicy,
): Modifier {
    val layout = LocalLinkpointLayout.current
    val lp = LocalLinkpoint.current
    val cs = MaterialTheme.colorScheme
    val glassEnabled = LocalGlassEffectsEnabled.current
    val cornerRadius = if (layout.cornerMedium > 0.dp) layout.cornerMedium else 12.dp
    val bevelThickness = if (LookResolver.isSharpBevel(layout) || layout.navChrome == NavChrome.WINAMP_CLASSIC) {
        2.dp
    } else {
        1.5.dp
    }
    val treatmentModifier = Modifier.themedSurfaceTreatment(
        surfaceTreatment = style.surfaceTreatment,
        resolvedContainer = containerColor,
        isLight = lp.isLight,
        colorScheme = cs,
        cornerRadius = cornerRadius,
        bevelThickness = bevelThickness,
        glassEnabled = glassEnabled,
        useShaderBackdrop = surfacePolicy.useShaderBackdrop,
        frostedRimBorderColor = surfacePolicy.frostedRimBorderColor,
    )
    val decorated = if (style.showCrtBrackets) {
        treatmentModifier.pipBoyCornerBrackets(color = cs.primary)
    } else {
        treatmentModifier
    }
    return this.then(decorated)
}

/**
 * Look-driven wrapper around Material 3 [DropdownMenu].
 *
 * Defaults [shape], [containerColor], [border], [tonalElevation], and [shadowElevation] from
 * [LocalLinkpointLook] so popup menus inherit the active layout pack's corner profile,
 * contrast-verified border, surface color, active [SurfaceTreatment], and pack-conditional shadow.
 */
@Composable
fun ThemedDropdownMenu(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    offset: DpOffset = DpOffset(0.dp, 0.dp),
    scrollState: ScrollState = rememberScrollState(),
    properties: PopupProperties = PopupProperties(focusable = true),
    shape: Shape = LocalLinkpointLook.current.panelShape,
    containerColor: Color = LocalLinkpointLook.current.panelSurface,
    tonalElevation: Dp = 0.dp,
    shadowElevation: Dp = resolveThemedDropdownContainerStyle(LocalLinkpointLook.current).shadowElevation,
    border: BorderStroke? = resolveThemedDropdownContainerStyle(LocalLinkpointLook.current).border,
    content: @Composable ColumnScope.() -> Unit,
) {
    val look = LocalLinkpointLook.current
    val cs = MaterialTheme.colorScheme
    val glassEnabled = LocalGlassEffectsEnabled.current
    val defaultStyle = resolveThemedDropdownContainerStyle(look)
    val (style, surfacePolicy) = resolveThemedDropdownSurfacePolicy(
        look = look,
        colorScheme = cs,
        glassEnabled = glassEnabled,
        containerColor = containerColor,
        tonalElevation = tonalElevation,
        shadowElevation = shadowElevation,
        border = border?.takeUnless { it == defaultStyle.border },
        useDefaultBorder = border == defaultStyle.border,
    )
    val surfaceModifier = Modifier.themedDropdownSurfaceTreatment(
        style = style,
        containerColor = containerColor,
        surfacePolicy = surfacePolicy,
    )
    DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismissRequest,
        modifier = modifier
            .then(surfaceModifier)
            .onPreviewKeyEvent { keyEvent ->
                if (shouldDismissOverlayOnKeyEvent(keyEvent.key, keyEvent.type, properties.dismissOnBackPress)) {
                    onDismissRequest()
                    true
                } else {
                    false
                }
            },
        offset = offset,
        scrollState = scrollState,
        properties = properties,
        shape = shape,
        containerColor = surfacePolicy.surfaceColor,
        tonalElevation = surfacePolicy.tonalElevation,
        shadowElevation = surfacePolicy.shadowElevation,
        border = surfacePolicy.surfaceBorder,
        content = content,
    )
}

/**
 * Look-driven wrapper around Material 3 [ExposedDropdownMenuBoxScope.ExposedDropdownMenu].
 *
 * Applies the same [LocalLinkpointLook] panel shape, surface, border, [SurfaceTreatment], and
 * elevation tokens as [ThemedDropdownMenu] so exposed dropdown popups match their styled trigger fields.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ExposedDropdownMenuBoxScope.ThemedExposedDropdownMenu(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    scrollState: ScrollState = rememberScrollState(),
    matchTextFieldWidth: Boolean = true,
    shape: Shape = LocalLinkpointLook.current.panelShape,
    containerColor: Color = LocalLinkpointLook.current.panelSurface,
    tonalElevation: Dp = 0.dp,
    shadowElevation: Dp = resolveThemedDropdownContainerStyle(LocalLinkpointLook.current).shadowElevation,
    border: BorderStroke? = resolveThemedDropdownContainerStyle(LocalLinkpointLook.current).border,
    content: @Composable ColumnScope.() -> Unit,
) {
    val look = LocalLinkpointLook.current
    val cs = MaterialTheme.colorScheme
    val glassEnabled = LocalGlassEffectsEnabled.current
    val defaultStyle = resolveThemedDropdownContainerStyle(look)
    val (style, surfacePolicy) = resolveThemedDropdownSurfacePolicy(
        look = look,
        colorScheme = cs,
        glassEnabled = glassEnabled,
        containerColor = containerColor,
        tonalElevation = tonalElevation,
        shadowElevation = shadowElevation,
        border = border?.takeUnless { it == defaultStyle.border },
        useDefaultBorder = border == defaultStyle.border,
    )
    val surfaceModifier = Modifier.themedDropdownSurfaceTreatment(
        style = style,
        containerColor = containerColor,
        surfacePolicy = surfacePolicy,
    )
    ExposedDropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismissRequest,
        modifier = modifier
            .semantics { testTagsAsResourceId = true }
            .then(surfaceModifier)
            .onPreviewKeyEvent { keyEvent ->
                if (shouldDismissOverlayOnKeyEvent(keyEvent.key, keyEvent.type, canDismiss = true)) {
                    onDismissRequest()
                    true
                } else {
                    false
                }
            },
        scrollState = scrollState,
        matchTextFieldWidth = matchTextFieldWidth,
        shape = shape,
        containerColor = surfacePolicy.surfaceColor,
        tonalElevation = surfacePolicy.tonalElevation,
        shadowElevation = surfacePolicy.shadowElevation,
        border = surfacePolicy.surfaceBorder,
        content = content,
    )
}

@Composable
internal fun resolveThemedDropdownMenuItemColors(
    look: ResolvedLook,
    colorScheme: ColorScheme,
    selected: Boolean?,
): MenuItemColors {
    val stateTokens = ThemedControlStateTokens.resolve(look, colorScheme)
    val isSelected = selected == true
    val textColor = if (isSelected) {
        stateTokens.dropdownSelectedContentColor
    } else {
        stateTokens.dropdownUnselectedContentColor
    }
    val iconColor = if (isSelected) {
        stateTokens.dropdownSelectedIconColor
    } else {
        stateTokens.dropdownUnselectedContentColor
    }
    val disabledColor = if (isSelected) {
        stateTokens.dropdownSelectedDisabledContentColor
    } else {
        stateTokens.dropdownDisabledContentColor
    }
    return MenuDefaults.itemColors(
        textColor = textColor,
        leadingIconColor = iconColor,
        trailingIconColor = iconColor,
        disabledTextColor = disabledColor,
        disabledLeadingIconColor = disabledColor,
        disabledTrailingIconColor = disabledColor,
    )
}

/**
 * Focus-ring-aware wrapper around Material 3 [DropdownMenuItem].
 *
 * Wires a shared [MutableInteractionSource] into both [DropdownMenuItem] and
 * [Modifier.linkpointFocusRingIndicator] using the active look's [app.linkpoint.viewer.theme.ResolvedLook.tileShape]
 * while enforcing a >= 48.dp minimum height (WCAG 2.2 SC 2.4.7, 1.4.11, 2.4.13, 2.5.8).
 * Optional [selected] and [stateDescription] expose selection or state semantics to assistive
 * technologies (WCAG 2.2 SC 4.1.2). When [selected] is `true`, applies a default themed selected
 * container tint and contrast-verified content colors from [ThemedControlStateTokens] while still
 * allowing callers to override [colors] or supply custom icons.
 */
@Composable
fun ThemedDropdownMenuItem(
    text: @Composable () -> Unit,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    leadingIcon: (@Composable () -> Unit)? = null,
    trailingIcon: (@Composable () -> Unit)? = null,
    enabled: Boolean = true,
    colors: MenuItemColors? = null,
    contentPadding: PaddingValues? = null,
    interactionSource: MutableInteractionSource? = null,
    playInteractionSound: Boolean = true,
    selected: Boolean? = null,
    stateDescription: String? = null,
) {
    val look = LocalLinkpointLook.current
    val cs = MaterialTheme.colorScheme
    val stateTokens = ThemedControlStateTokens.resolve(look, cs)
    val resolvedColors = colors ?: resolveThemedDropdownMenuItemColors(look, cs, selected)
    val resolvedContentPadding = contentPadding ?: look.densityTokens.menuItemContentPadding
    val performUiAudio = rememberUiAudioPerformer()
    val resolvedInteractionSource = interactionSource ?: remember { MutableInteractionSource() }
    val stateSemantics = buildThemedButtonStateSemantics(
        selected = selected,
        stateDescription = stateDescription,
    )
    val sizedModifier = modifier
        .then(
            if (stateSemantics != null) {
                Modifier.semantics(properties = stateSemantics)
            } else {
                Modifier
            },
        )
        .defaultMinSize(minHeight = look.densityTokens.minTouchTarget)
        .minimumInteractiveComponentSize()
        .then(
            if (selected == true) {
                Modifier.background(stateTokens.dropdownSelectedContainerColor, look.tileShape)
            } else {
                Modifier
            },
        )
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
            colors = resolvedColors,
            contentPadding = resolvedContentPadding,
            interactionSource = resolvedInteractionSource,
        )
    }
}

internal data class ThemedClickableSurfaceColors(
    val containerColor: Color,
    val contentColor: Color,
    val border: BorderStroke?,
)

internal fun resolveThemedClickableSurfaceColors(
    enabled: Boolean,
    color: Color,
    contentColor: Color,
    border: BorderStroke?,
): ThemedClickableSurfaceColors {
    if (enabled) {
        return ThemedClickableSurfaceColors(
            containerColor = color,
            contentColor = contentColor,
            border = border,
        )
    }
    val disabledAlpha = ThemedControlStateTokens.DISABLED_ALPHA
    val dimmedContainer = if (color == Color.Transparent) {
        Color.Transparent
    } else {
        color.copy(alpha = color.alpha * disabledAlpha)
    }
    val dimmedContent = contentColor.copy(alpha = contentColor.alpha * disabledAlpha)
    val dimmedBorder = border?.let { stroke ->
        val solidColor = (stroke.brush as? SolidColor)?.value
        if (solidColor != null) {
            BorderStroke(stroke.width, solidColor.copy(alpha = solidColor.alpha * disabledAlpha))
        } else {
            stroke
        }
    }
    return ThemedClickableSurfaceColors(
        containerColor = dimmedContainer,
        contentColor = dimmedContent,
        border = dimmedBorder,
    )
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
    val resolvedSurfaceColors = resolveThemedClickableSurfaceColors(
        enabled = enabled,
        color = color,
        contentColor = contentColor,
        border = border,
    )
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
            color = resolvedSurfaceColors.containerColor,
            contentColor = resolvedSurfaceColors.contentColor,
            tonalElevation = tonalElevation,
            shadowElevation = shadowElevation,
            border = resolvedSurfaceColors.border,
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

/**
 * Returns an opaque, WCAG 2.1 AA contrast-verified `(container, content)` pair for
 * high-emphasis surfaces (active shell tabs, alert banners, status cards, and badges).
 */
@Composable
fun themedOpaqueContainerColors(tone: ContainerTone): ContrastSafeContainerColors = MaterialTheme.colorScheme.opaqueContainerColors(tone)

/**
 * Returns a subtle translucent container tint capped at [MAX_SUBTLE_CONTAINER_TINT_ALPHA] (`0.22f`)
 * and verified at >= 4.5:1 WCAG 2.1 AA contrast against `onSurface`, `onSurfaceVariant`, and
 * `primary` when composited over `surface` and `surfaceContainerHigh`.
 */
@Composable
fun themedSubtleContainerTint(
    tone: ContainerTone,
    alpha: Float = MAX_SUBTLE_CONTAINER_TINT_ALPHA,
): Color = MaterialTheme.colorScheme.subtleContainerTint(tone, alpha)
