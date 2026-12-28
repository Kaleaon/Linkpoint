package app.linkpoint.viewer.ui

import android.view.KeyEvent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Gamepad
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsPropertyReceiver
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.linkpoint.viewer.R
import app.linkpoint.viewer.input.ActionCategory
import app.linkpoint.viewer.input.GamepadButtonCatalog
import app.linkpoint.viewer.input.GamepadButtonSpec
import app.linkpoint.viewer.input.GamepadLiveState
import app.linkpoint.viewer.input.GamepadPreset
import app.linkpoint.viewer.input.InputConfig
import app.linkpoint.viewer.input.KeyChord
import app.linkpoint.viewer.input.LeftStickMode
import app.linkpoint.viewer.input.WorldAction
import app.linkpoint.viewer.theme.ContainerTone
import app.linkpoint.viewer.theme.opaqueContainerColors
import app.linkpoint.viewer.ui.components.HapticEffect
import app.linkpoint.viewer.ui.components.LocaleFormatters
import app.linkpoint.viewer.ui.components.ThemedButton
import app.linkpoint.viewer.ui.components.ThemedButtonVariant
import app.linkpoint.viewer.ui.components.ThemedChip
import app.linkpoint.viewer.ui.components.ThemedDialog
import app.linkpoint.viewer.ui.components.ThemedFlowActionRow
import app.linkpoint.viewer.ui.components.ThemedHudChip
import app.linkpoint.viewer.ui.components.ThemedRadioRow
import app.linkpoint.viewer.ui.components.ThemedToolPanel
import app.linkpoint.viewer.ui.components.audioSelectable
import app.linkpoint.viewer.ui.components.rememberHapticPerformer
import kotlin.math.abs
import kotlin.math.roundToInt

/** Concise 1-2 word badge names shown inside physical controller button hotspots. */
internal object ControllerMappingLabels {
    fun shortActionLabel(action: WorldAction?): String = when (action) {
        null -> "Unbound"
        WorldAction.MOVE_FORWARD -> "Move Fwd"
        WorldAction.MOVE_BACKWARD -> "Move Back"
        WorldAction.TURN_LEFT -> "Turn Left"
        WorldAction.TURN_RIGHT -> "Turn Right"
        WorldAction.STRAFE_LEFT -> "Strafe L"
        WorldAction.STRAFE_RIGHT -> "Strafe R"
        WorldAction.JUMP_FLY_UP -> "Jump / Up"
        WorldAction.CROUCH_FLY_DOWN -> "Crouch / Dn"
        WorldAction.TOGGLE_FLY -> "Toggle Fly"
        WorldAction.TOGGLE_RUN -> "Always Run"
        WorldAction.TOGGLE_MOUSELOOK -> "Mouselook"
        WorldAction.RESET_CAMERA -> "Reset Cam"
        WorldAction.ZOOM_IN -> "Zoom In"
        WorldAction.ZOOM_OUT -> "Zoom Out"
        WorldAction.ORBIT_UP -> "Orbit Up"
        WorldAction.ORBIT_DOWN -> "Orbit Down"
        WorldAction.ORBIT_LEFT -> "Orbit Left"
        WorldAction.ORBIT_RIGHT -> "Orbit Right"
        WorldAction.INTERACT_RETICLE -> "Interact"
        WorldAction.PRIMARY_FIRE -> "Fire"
        WorldAction.RELEASE_CONTROLS -> "Release Keys"
        WorldAction.SIT_OR_STAND -> "Sit / Stand"
        WorldAction.SIT_ON_GROUND -> "Ground Sit"
        WorldAction.TOGGLE_VOICE_MUTE -> "Voice Mic"
        WorldAction.FOCUS_CHAT -> "Local Chat"
        WorldAction.TOGGLE_ZEN_HUD -> "Hide HUD"
        WorldAction.OPEN_QUICK_MENU -> "Quick Menu"
        WorldAction.TOGGLE_MASTER_MUTE -> "Mute Audio"
    }

    fun leftStickSummary(mode: LeftStickMode): String = when (mode) {
        LeftStickMode.SL_STRAFE -> "Move & Strafe"
        LeftStickMode.SL_TURN -> "Move & Turn"
    }

    fun rightStickSummary(config: InputConfig): String = buildString {
        append("Camera Rotate")
        if (config.invertLookY || config.invertLookX) {
            append(" (Inv")
            if (config.invertLookX) append(" X")
            if (config.invertLookY) append(" Y")
            append(")")
        }
    }
}

/** Pure accessibility formatting and reflow helpers for the Visual Controller Mapper. */
internal object ControllerMappingAccessibility {
    const val CLUSTER_STACK_BREAKPOINT_DP: Float = 420f

    fun shouldStackControllerClusters(maxWidthDp: Float): Boolean = maxWidthDp < CLUSTER_STACK_BREAKPOINT_DP

    /** Quantizes a normalized trigger pull in [0, 1] to 10% steps to avoid TalkBack drift spam. */
    fun quantizePercent10(value: Float): Int {
        if (!value.isFinite()) return 0
        val clamped = value.coerceIn(0f, 1f)
        return ((clamped * 10f).roundToInt() * 10).coerceIn(0, 100)
    }

    /** Quantizes a signed stick axis in [-1, 1] to 10% steps to avoid TalkBack drift spam. */
    fun quantizeSignedPercent10(value: Float): Int {
        if (!value.isFinite()) return 0
        val clamped = value.coerceIn(-1f, 1f)
        return ((clamped * 10f).roundToInt() * 10).coerceIn(-100, 100)
    }

    fun hotspotVisibleLabel(
        spec: GamepadButtonSpec,
        boundAction: WorldAction?,
    ): String = "${spec.shortGlyph} ${ControllerMappingLabels.shortActionLabel(boundAction)}"

    fun hotspotContentDescription(
        spec: GamepadButtonSpec,
        boundAction: WorldAction?,
    ): String {
        val shortAction = ControllerMappingLabels.shortActionLabel(boundAction)
        val visibleLabel = "${spec.shortGlyph} $shortAction"
        val fullAction = boundAction?.label
        val details = buildList {
            if (!spec.fullName.equals(spec.shortGlyph, ignoreCase = true)) {
                add(spec.fullName)
            }
            if (fullAction != null && !fullAction.equals(shortAction, ignoreCase = true)) {
                add(fullAction)
            }
        }
        return if (details.isEmpty()) visibleLabel else "$visibleLabel, ${details.joinToString(", ")}"
    }

    fun hotspotStateDescription(
        pressed: Boolean,
        selected: Boolean,
        isBound: Boolean,
        analogPull: Float = 0f,
    ): String = buildList {
        if (selected) add("Selected")
        if (pressed) add("Pressed")
        val pullPercent = quantizePercent10(analogPull)
        if (pullPercent > 0) add("Pulled $pullPercent%")
        add(if (isBound) "Bound" else "Unbound")
    }.joinToString(", ")

    fun pickerChipContentDescription(
        spec: GamepadButtonSpec,
        owner: WorldAction?,
    ): String {
        val prefix = if (spec.fullName.equals(spec.shortGlyph, ignoreCase = true)) {
            spec.shortGlyph
        } else {
            "${spec.shortGlyph}, ${spec.fullName}"
        }
        return if (owner != null) {
            "$prefix (currently ${owner.label})"
        } else {
            prefix
        }
    }

    fun analogStickContentDescription(
        stickTitle: String,
        roleLabel: String,
        axisX: Float,
        axisY: Float,
    ): String {
        val qx = quantizeSignedPercent10(axisX)
        val qy = quantizeSignedPercent10(axisY)
        if (qx == 0 && qy == 0) {
            return "$stickTitle, $roleLabel, centered"
        }
        val deflection = buildList {
            if (qx < 0) {
                add("left ${-qx}%")
            } else if (qx > 0) {
                add("right $qx%")
            }
            if (qy < 0) {
                add("up ${-qy}%")
            } else if (qy > 0) {
                add("down $qy%")
            }
        }.joinToString(", ")
        return "$stickTitle, $roleLabel, $deflection"
    }

    fun buildAnalogStickCanvasSemantics(
        stickTitle: String,
        roleLabel: String,
        axisX: Float,
        axisY: Float,
    ): SemanticsPropertyReceiver.() -> Unit {
        val description = analogStickContentDescription(stickTitle, roleLabel, axisX, axisY)
        return {
            role = Role.Image
            contentDescription = description
        }
    }
}

/**
 * Interactive visual mapping interface for binding physical game controller buttons to
 * Second Life in-world actions (jump/fly, camera rotation, movement, zoom, interact, etc.).
 */
@Composable
fun VisualGameControllerPanel(
    config: InputConfig,
    connectedGamepads: List<String>,
    liveState: GamepadLiveState,
    selectedButtonCode: Int?,
    onSelectButton: (Int) -> Unit,
    onApplyPreset: (GamepadPreset) -> Unit,
    onChangeLeftStickMode: (LeftStickMode) -> Unit,
    onClearAllGamepad: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    val performHaptic = rememberHapticPerformer()
    val activePreset = remember(config) { config.matchingGamepadPreset() }

    val subtitleText = when {
        connectedGamepads.isNotEmpty() ->
            "Connected: ${connectedGamepads.joinToString(", ")} · Tap any button to bind"

        !config.gamepadEnabled ->
            "Controller disabled above · Tap any button to pre-configure SL bindings"

        else ->
            "Tap any physical button below to assign jumping, camera, or movement"
    }

    ThemedToolPanel(
        title = stringResource(R.string.settings_controller_mapping_panel_title),
        subtitle = subtitleText,
        accentColor = cs.secondary,
        modifier = modifier.testTag("visual_controller_panel"),
    ) {
        // Preset strip matching Second Life control layouts
        ThemedFlowActionRow(
            modifier = Modifier.selectableGroup(),
        ) {
            for (preset in GamepadPreset.entries) {
                val isSelected = activePreset == preset
                ThemedChip(
                    selected = isSelected,
                    onClick = {
                        performHaptic(HapticEffect.SELECTION_TICK)
                        onApplyPreset(preset)
                    },
                    leadingIcon = if (isSelected) {
                        { Icon(Icons.Filled.Check, contentDescription = null, modifier = Modifier.size(16.dp)) }
                    } else {
                        null
                    },
                    label = { Text(stringResource(preset.labelRes)) },
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("gamepad_preset_${preset.name.lowercase()}"),
                )
            }
            ThemedButton(
                onClick = {
                    performHaptic(HapticEffect.CHIP_TAP)
                    onClearAllGamepad()
                },
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("gamepad_clear_all_button"),
                variant = ThemedButtonVariant.OUTLINED,
            ) {
                Icon(Icons.Filled.Close, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text(stringResource(R.string.settings_controller_mapping_dia_clear_pad))
            }
        }

        Text(
            text = activePreset?.let { stringResource(it.summaryRes) }
                ?: stringResource(R.string.settings_controller_mapping_custom_summary),
            style = MaterialTheme.typography.labelSmall,
            color = cs.onSurfaceVariant,
        )

        // Interactive physical controller diagram
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .testTag("visual_controller_diagram"),
        ) {
            val isWide = maxWidth >= 520.dp
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                // Shoulder Triggers & Bumpers (LT, LB ... RB, RT)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    ShoulderButtonHotspot(
                        spec = GamepadButtonCatalog.byKeyCode(KeyEvent.KEYCODE_BUTTON_L2)!!,
                        boundAction = config.actionForGamepadButton(KeyEvent.KEYCODE_BUTTON_L2),
                        pressed = KeyEvent.KEYCODE_BUTTON_L2 in liveState.pressedButtons,
                        selected = selectedButtonCode == KeyEvent.KEYCODE_BUTTON_L2,
                        analogPull = liveState.leftTrigger,
                        onClick = { onSelectButton(KeyEvent.KEYCODE_BUTTON_L2) },
                        modifier = Modifier.weight(1f),
                    )
                    ShoulderButtonHotspot(
                        spec = GamepadButtonCatalog.byKeyCode(KeyEvent.KEYCODE_BUTTON_L1)!!,
                        boundAction = config.actionForGamepadButton(KeyEvent.KEYCODE_BUTTON_L1),
                        pressed = KeyEvent.KEYCODE_BUTTON_L1 in liveState.pressedButtons,
                        selected = selectedButtonCode == KeyEvent.KEYCODE_BUTTON_L1,
                        analogPull = 0f,
                        onClick = { onSelectButton(KeyEvent.KEYCODE_BUTTON_L1) },
                        modifier = Modifier.weight(1f),
                    )
                    ShoulderButtonHotspot(
                        spec = GamepadButtonCatalog.byKeyCode(KeyEvent.KEYCODE_BUTTON_R1)!!,
                        boundAction = config.actionForGamepadButton(KeyEvent.KEYCODE_BUTTON_R1),
                        pressed = KeyEvent.KEYCODE_BUTTON_R1 in liveState.pressedButtons,
                        selected = selectedButtonCode == KeyEvent.KEYCODE_BUTTON_R1,
                        analogPull = 0f,
                        onClick = { onSelectButton(KeyEvent.KEYCODE_BUTTON_R1) },
                        modifier = Modifier.weight(1f),
                    )
                    ShoulderButtonHotspot(
                        spec = GamepadButtonCatalog.byKeyCode(KeyEvent.KEYCODE_BUTTON_R2)!!,
                        boundAction = config.actionForGamepadButton(KeyEvent.KEYCODE_BUTTON_R2),
                        pressed = KeyEvent.KEYCODE_BUTTON_R2 in liveState.pressedButtons,
                        selected = selectedButtonCode == KeyEvent.KEYCODE_BUTTON_R2,
                        analogPull = liveState.rightTrigger,
                        onClick = { onSelectButton(KeyEvent.KEYCODE_BUTTON_R2) },
                        modifier = Modifier.weight(1f),
                    )
                }

                // Contoured Controller Deck holding D-Pad, Analog Sticks, Center buttons, and Face Diamond
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(MaterialTheme.shapes.large)
                        .background(cs.surfaceContainerLow)
                        .border(1.dp, cs.outlineVariant.copy(alpha = 0.65f), MaterialTheme.shapes.large),
                ) {
                    ControllerSilhouetteBackdrop(
                        modifier = Modifier
                            .matchParentSize()
                            .padding(8.dp),
                    )

                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = if (isWide) 18.dp else 10.dp, vertical = 14.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        // Top Deck: D-Pad (Left) · Select/Start (Center) · Face A/B/X/Y Diamond (Right)
                        BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                            if (ControllerMappingAccessibility.shouldStackControllerClusters(maxWidth.value)) {
                                Column(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    DpadCluster(
                                        config = config,
                                        liveState = liveState,
                                        selectedButtonCode = selectedButtonCode,
                                        onSelectButton = onSelectButton,
                                        modifier = Modifier.fillMaxWidth(),
                                    )

                                    CenterMenuCluster(
                                        config = config,
                                        liveState = liveState,
                                        selectedButtonCode = selectedButtonCode,
                                        onSelectButton = onSelectButton,
                                        modifier = Modifier.fillMaxWidth(),
                                    )

                                    FaceDiamondCluster(
                                        config = config,
                                        liveState = liveState,
                                        selectedButtonCode = selectedButtonCode,
                                        onSelectButton = onSelectButton,
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                }
                            } else {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    DpadCluster(
                                        config = config,
                                        liveState = liveState,
                                        selectedButtonCode = selectedButtonCode,
                                        onSelectButton = onSelectButton,
                                        modifier = Modifier.weight(1f),
                                    )

                                    CenterMenuCluster(
                                        config = config,
                                        liveState = liveState,
                                        selectedButtonCode = selectedButtonCode,
                                        onSelectButton = onSelectButton,
                                        modifier = Modifier.padding(horizontal = 4.dp),
                                    )

                                    FaceDiamondCluster(
                                        config = config,
                                        liveState = liveState,
                                        selectedButtonCode = selectedButtonCode,
                                        onSelectButton = onSelectButton,
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                            }
                        }

                        HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.35f))

                        // Lower Deck: Twin Analog Sticks + L3/R3 Click Hotspots
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            AnalogStickCard(
                                stickTitle = stringResource(R.string.settings_controller_left_stick),
                                roleLabel = ControllerMappingLabels.leftStickSummary(config.leftStickMode),
                                axisX = liveState.leftStickX,
                                axisY = liveState.leftStickY,
                                clickSpec = GamepadButtonCatalog.byKeyCode(KeyEvent.KEYCODE_BUTTON_THUMBL)!!,
                                boundClickAction = config.actionForGamepadButton(KeyEvent.KEYCODE_BUTTON_THUMBL),
                                clickPressed = KeyEvent.KEYCODE_BUTTON_THUMBL in liveState.pressedButtons,
                                clickSelected = selectedButtonCode == KeyEvent.KEYCODE_BUTTON_THUMBL,
                                onClickStickButton = { onSelectButton(KeyEvent.KEYCODE_BUTTON_THUMBL) },
                                modifier = Modifier.weight(1f),
                            )

                            AnalogStickCard(
                                stickTitle = stringResource(R.string.settings_controller_right_stick),
                                roleLabel = ControllerMappingLabels.rightStickSummary(config),
                                axisX = liveState.rightStickX,
                                axisY = liveState.rightStickY,
                                clickSpec = GamepadButtonCatalog.byKeyCode(KeyEvent.KEYCODE_BUTTON_THUMBR)!!,
                                boundClickAction = config.actionForGamepadButton(KeyEvent.KEYCODE_BUTTON_THUMBR),
                                clickPressed = KeyEvent.KEYCODE_BUTTON_THUMBR in liveState.pressedButtons,
                                clickSelected = selectedButtonCode == KeyEvent.KEYCODE_BUTTON_THUMBR,
                                onClickStickButton = { onSelectButton(KeyEvent.KEYCODE_BUTTON_THUMBR) },
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }
            }
        }

        // Left Stick horizontal axis SL mode toggle (Strafe vs Turn)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .selectableGroup(),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = stringResource(R.string.settings_controller_mapping_dia_left_stick_horizontal_axis),
                style = MaterialTheme.typography.labelMedium,
                color = cs.onSurface,
            )
            for (mode in LeftStickMode.entries) {
                ThemedRadioRow(
                    title = stringResource(mode.labelRes),
                    summary = stringResource(mode.summaryRes),
                    selected = config.leftStickMode == mode,
                    onClick = { onChangeLeftStickMode(mode) },
                    modifier = Modifier.testTag("left_stick_mode_${mode.name.lowercase()}"),
                )
            }
        }

        // Live hardware feedback line when physical controller buttons are pressed
        val lastCode = liveState.lastButtonCode
        if (lastCode != null || liveState.pressedButtons.isNotEmpty()) {
            val activeNames = liveState.pressedButtons.map { KeyChord.gamepadButtonLabel(it) }
            val statusLine = if (activeNames.isNotEmpty()) {
                val action = config.actionForGamepadButton(liveState.pressedButtons.first())
                val actionSuffix = if (action != null) " ${LocaleFormatters.directionalArrow()} ${stringResource(action.labelRes)}" else " (Unbound)"
                "Pressed: ${activeNames.joinToString(" + ")}$actionSuffix"
            } else {
                "Last button pressed: ${KeyChord.gamepadButtonLabel(lastCode ?: 0)}"
            }
            val statusColors = cs.opaqueContainerColors(ContainerTone.SECONDARY)
            Surface(
                shape = MaterialTheme.shapes.small,
                color = statusColors.container,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Filled.Gamepad, contentDescription = null, tint = statusColors.content, modifier = Modifier.size(16.dp))
                    Text(
                        text = statusLine,
                        style = MaterialTheme.typography.labelMedium,
                        color = statusColors.content,
                    )
                }
            }
        }
    }
}

@Composable
private fun ControllerSilhouetteBackdrop(modifier: Modifier = Modifier) {
    val cs = MaterialTheme.colorScheme
    val contour = cs.outlineVariant.copy(alpha = 0.25f)
    val bridge = cs.surfaceContainerHighest.copy(alpha = 0.35f)
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        if (w <= 0f || h <= 0f) return@Canvas

        // Soft symmetrical twin-grip silhouette behind interactive button clusters
        val bodyPath = Path().apply {
            moveTo(w * 0.14f, h * 0.08f)
            lineTo(w * 0.86f, h * 0.08f)
            cubicTo(w * 0.96f, h * 0.08f, w * 0.99f, h * 0.42f, w * 0.94f, h * 0.88f)
            cubicTo(w * 0.90f, h * 0.98f, w * 0.76f, h * 0.96f, w * 0.68f, h * 0.80f)
            lineTo(w * 0.32f, h * 0.80f)
            cubicTo(w * 0.24f, h * 0.96f, w * 0.10f, h * 0.98f, w * 0.06f, h * 0.88f)
            cubicTo(w * 0.01f, h * 0.42f, w * 0.04f, h * 0.08f, w * 0.14f, h * 0.08f)
            close()
        }
        drawPath(path = bodyPath, color = bridge)
        drawPath(path = bodyPath, color = contour, style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round))

        // Subtle center guide line separating left/right grip zones
        drawRoundRect(
            color = contour,
            topLeft = Offset(w * 0.495f, h * 0.12f),
            size = Size(width = 1.dp.toPx(), height = h * 0.62f),
            cornerRadius = CornerRadius(1.dp.toPx()),
        )
    }
}

@Composable
private fun ShoulderButtonHotspot(
    spec: GamepadButtonSpec,
    boundAction: WorldAction?,
    pressed: Boolean,
    selected: Boolean,
    analogPull: Float,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    val performHaptic = rememberHapticPerformer()
    val boundLabel = ControllerMappingLabels.shortActionLabel(boundAction)
    val isBound = boundAction != null

    val targetContainer = when {
        pressed -> cs.primary
        selected -> cs.secondaryContainer
        isBound -> cs.surfaceContainerHighest
        else -> cs.surfaceContainer
    }
    val container by animateColorAsState(targetContainer, spring(stiffness = Spring.StiffnessMediumLow), label = "shoulder_bg")
    val contentColor = when {
        pressed -> cs.onPrimary
        selected -> cs.onSecondaryContainer
        isBound -> cs.onSurface
        else -> cs.onSurfaceVariant
    }
    val borderColor = when {
        pressed -> cs.primary
        selected -> cs.secondary
        isBound -> cs.primary.copy(alpha = 0.45f)
        else -> cs.outlineVariant
    }

    Surface(
        modifier = modifier
            .defaultMinSize(minHeight = 52.dp)
            .clip(MaterialTheme.shapes.medium)
            .audioSelectable(
                selected = selected,
                role = Role.Button,
            ) {
                performHaptic(HapticEffect.CHIP_TAP)
                onClick()
            }
            .let { mod ->
                val mapActionLabel = stringResource(R.string.settings_controller_map_button_action, spec.fullName)
                mod.clearAndSetSemantics {
                    role = Role.Button
                    contentDescription = ControllerMappingAccessibility.hotspotContentDescription(spec, boundAction)
                    stateDescription = ControllerMappingAccessibility.hotspotStateDescription(
                        pressed = pressed,
                        selected = selected,
                        isBound = isBound,
                        analogPull = analogPull,
                    )
                    onClick(label = mapActionLabel) {
                        onClick()
                        true
                    }
                }
            }
            .testTag("pad_hotspot_${spec.keyCode}"),
        shape = MaterialTheme.shapes.medium,
        color = container,
        border = BorderStroke(if (selected || pressed) 2.dp else 1.dp, borderColor),
    ) {
        Box(modifier = Modifier.fillMaxWidth()) {
            if (analogPull > 0.02f) {
                Box(
                    modifier = Modifier
                        .matchParentSize()
                        .padding(bottom = 1.dp),
                    contentAlignment = Alignment.BottomStart,
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(analogPull.coerceIn(0f, 1f))
                            .height(4.dp)
                            .background(cs.primary),
                    )
                }
            }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 6.dp, vertical = 6.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = spec.shortGlyph,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold,
                    color = if (pressed) cs.onPrimary else cs.primary,
                    maxLines = 1,
                )
                Text(
                    text = boundLabel,
                    style = MaterialTheme.typography.labelSmall,
                    color = contentColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
}

@Composable
private fun DpadCluster(
    config: InputConfig,
    liveState: GamepadLiveState,
    selectedButtonCode: Int?,
    onSelectButton: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            text = stringResource(R.string.settings_controller_mapping_dia_d_pad),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            letterSpacing = 0.8.sp,
        )
        PadNodeButton(
            spec = GamepadButtonCatalog.byKeyCode(KeyEvent.KEYCODE_DPAD_UP)!!,
            boundAction = config.actionForGamepadButton(KeyEvent.KEYCODE_DPAD_UP),
            pressed = KeyEvent.KEYCODE_DPAD_UP in liveState.pressedButtons,
            selected = selectedButtonCode == KeyEvent.KEYCODE_DPAD_UP,
            onClick = { onSelectButton(KeyEvent.KEYCODE_DPAD_UP) },
        )
        Row(
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            PadNodeButton(
                spec = GamepadButtonCatalog.byKeyCode(KeyEvent.KEYCODE_DPAD_LEFT)!!,
                boundAction = config.actionForGamepadButton(KeyEvent.KEYCODE_DPAD_LEFT),
                pressed = KeyEvent.KEYCODE_DPAD_LEFT in liveState.pressedButtons,
                selected = selectedButtonCode == KeyEvent.KEYCODE_DPAD_LEFT,
                onClick = { onSelectButton(KeyEvent.KEYCODE_DPAD_LEFT) },
            )
            PadNodeButton(
                spec = GamepadButtonCatalog.byKeyCode(KeyEvent.KEYCODE_DPAD_RIGHT)!!,
                boundAction = config.actionForGamepadButton(KeyEvent.KEYCODE_DPAD_RIGHT),
                pressed = KeyEvent.KEYCODE_DPAD_RIGHT in liveState.pressedButtons,
                selected = selectedButtonCode == KeyEvent.KEYCODE_DPAD_RIGHT,
                onClick = { onSelectButton(KeyEvent.KEYCODE_DPAD_RIGHT) },
            )
        }
        PadNodeButton(
            spec = GamepadButtonCatalog.byKeyCode(KeyEvent.KEYCODE_DPAD_DOWN)!!,
            boundAction = config.actionForGamepadButton(KeyEvent.KEYCODE_DPAD_DOWN),
            pressed = KeyEvent.KEYCODE_DPAD_DOWN in liveState.pressedButtons,
            selected = selectedButtonCode == KeyEvent.KEYCODE_DPAD_DOWN,
            onClick = { onSelectButton(KeyEvent.KEYCODE_DPAD_DOWN) },
        )
    }
}

@Composable
private fun FaceDiamondCluster(
    config: InputConfig,
    liveState: GamepadLiveState,
    selectedButtonCode: Int?,
    onSelectButton: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            text = stringResource(R.string.settings_controller_mapping_dia_actions),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            letterSpacing = 0.8.sp,
        )
        PadNodeButton(
            spec = GamepadButtonCatalog.byKeyCode(KeyEvent.KEYCODE_BUTTON_Y)!!,
            boundAction = config.actionForGamepadButton(KeyEvent.KEYCODE_BUTTON_Y),
            pressed = KeyEvent.KEYCODE_BUTTON_Y in liveState.pressedButtons,
            selected = selectedButtonCode == KeyEvent.KEYCODE_BUTTON_Y,
            onClick = { onSelectButton(KeyEvent.KEYCODE_BUTTON_Y) },
        )
        Row(
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            PadNodeButton(
                spec = GamepadButtonCatalog.byKeyCode(KeyEvent.KEYCODE_BUTTON_X)!!,
                boundAction = config.actionForGamepadButton(KeyEvent.KEYCODE_BUTTON_X),
                pressed = KeyEvent.KEYCODE_BUTTON_X in liveState.pressedButtons,
                selected = selectedButtonCode == KeyEvent.KEYCODE_BUTTON_X,
                onClick = { onSelectButton(KeyEvent.KEYCODE_BUTTON_X) },
            )
            PadNodeButton(
                spec = GamepadButtonCatalog.byKeyCode(KeyEvent.KEYCODE_BUTTON_B)!!,
                boundAction = config.actionForGamepadButton(KeyEvent.KEYCODE_BUTTON_B),
                pressed = KeyEvent.KEYCODE_BUTTON_B in liveState.pressedButtons,
                selected = selectedButtonCode == KeyEvent.KEYCODE_BUTTON_B,
                onClick = { onSelectButton(KeyEvent.KEYCODE_BUTTON_B) },
            )
        }
        PadNodeButton(
            spec = GamepadButtonCatalog.byKeyCode(KeyEvent.KEYCODE_BUTTON_A)!!,
            boundAction = config.actionForGamepadButton(KeyEvent.KEYCODE_BUTTON_A),
            pressed = KeyEvent.KEYCODE_BUTTON_A in liveState.pressedButtons,
            selected = selectedButtonCode == KeyEvent.KEYCODE_BUTTON_A,
            onClick = { onSelectButton(KeyEvent.KEYCODE_BUTTON_A) },
        )
    }
}

@Composable
private fun CenterMenuCluster(
    config: InputConfig,
    liveState: GamepadLiveState,
    selectedButtonCode: Int?,
    onSelectButton: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        PadNodeButton(
            spec = GamepadButtonCatalog.byKeyCode(KeyEvent.KEYCODE_BUTTON_SELECT)!!,
            boundAction = config.actionForGamepadButton(KeyEvent.KEYCODE_BUTTON_SELECT),
            pressed = KeyEvent.KEYCODE_BUTTON_SELECT in liveState.pressedButtons,
            selected = selectedButtonCode == KeyEvent.KEYCODE_BUTTON_SELECT,
            onClick = { onSelectButton(KeyEvent.KEYCODE_BUTTON_SELECT) },
        )
        PadNodeButton(
            spec = GamepadButtonCatalog.byKeyCode(KeyEvent.KEYCODE_BUTTON_START)!!,
            boundAction = config.actionForGamepadButton(KeyEvent.KEYCODE_BUTTON_START),
            pressed = KeyEvent.KEYCODE_BUTTON_START in liveState.pressedButtons,
            selected = selectedButtonCode == KeyEvent.KEYCODE_BUTTON_START,
            onClick = { onSelectButton(KeyEvent.KEYCODE_BUTTON_START) },
        )
    }
}

@Composable
private fun PadNodeButton(
    spec: GamepadButtonSpec,
    boundAction: WorldAction?,
    pressed: Boolean,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    val performHaptic = rememberHapticPerformer()
    val isBound = boundAction != null
    val shortAction = ControllerMappingLabels.shortActionLabel(boundAction)

    val bgColor by animateColorAsState(
        targetValue = when {
            pressed -> cs.primary
            selected -> cs.secondaryContainer
            isBound -> cs.surfaceContainerHighest
            else -> cs.surface
        },
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "pad_node_bg_${spec.keyCode}",
    )
    val glyphColor = when {
        pressed -> cs.onPrimary
        selected -> cs.onSecondaryContainer
        isBound -> cs.primary
        else -> cs.onSurfaceVariant
    }
    val subColor = when {
        pressed -> cs.onPrimary.copy(alpha = 0.92f)
        selected -> cs.onSecondaryContainer
        isBound -> cs.onSurface
        else -> cs.onSurfaceVariant
    }
    val borderColor = when {
        pressed -> cs.primary
        selected -> cs.secondary
        isBound -> cs.primary.copy(alpha = 0.5f)
        else -> cs.outlineVariant
    }

    Surface(
        modifier = modifier
            .defaultMinSize(minWidth = 56.dp, minHeight = 48.dp)
            .clip(MaterialTheme.shapes.medium)
            .audioSelectable(
                selected = selected,
                role = Role.Button,
            ) {
                performHaptic(HapticEffect.CHIP_TAP)
                onClick()
            }
            .let { mod ->
                val mapActionLabel = stringResource(R.string.settings_controller_map_button_action, spec.fullName)
                mod.clearAndSetSemantics {
                    role = Role.Button
                    contentDescription = ControllerMappingAccessibility.hotspotContentDescription(spec, boundAction)
                    stateDescription = ControllerMappingAccessibility.hotspotStateDescription(
                        pressed = pressed,
                        selected = selected,
                        isBound = isBound,
                    )
                    onClick(label = mapActionLabel) {
                        onClick()
                        true
                    }
                }
            }
            .testTag("pad_hotspot_${spec.keyCode}"),
        shape = MaterialTheme.shapes.medium,
        color = bgColor,
        border = BorderStroke(if (selected || pressed) 2.dp else 1.dp, borderColor),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 4.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Text(
                text = spec.shortGlyph,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Bold,
                color = glyphColor,
                maxLines = 1,
            )
            Text(
                text = shortAction,
                style = MaterialTheme.typography.labelSmall,
                color = subColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
            )
        }
    }
}

@Composable
private fun AnalogStickCard(
    stickTitle: String,
    roleLabel: String,
    axisX: Float,
    axisY: Float,
    clickSpec: GamepadButtonSpec,
    boundClickAction: WorldAction?,
    clickPressed: Boolean,
    clickSelected: Boolean,
    onClickStickButton: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    val animX by animateFloatAsState(axisX.coerceIn(-1f, 1f), spring(stiffness = Spring.StiffnessMedium), label = "sx")
    val animY by animateFloatAsState(axisY.coerceIn(-1f, 1f), spring(stiffness = Spring.StiffnessMedium), label = "sy")
    val stickActive = abs(axisX) > 0.04f || abs(axisY) > 0.04f

    Surface(
        modifier = modifier,
        shape = MaterialTheme.shapes.medium,
        color = cs.surfaceContainer,
        border = BorderStroke(1.dp, if (stickActive) cs.primary else cs.outlineVariant.copy(alpha = 0.6f)),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val socketBg = cs.surfaceContainerHighest
            val ringStroke = if (stickActive) cs.primary else cs.outline
            val puckColor = if (stickActive || clickPressed) cs.primary else cs.secondary
            Canvas(
                modifier = Modifier
                    .size(44.dp)
                    .semantics(
                        properties = ControllerMappingAccessibility.buildAnalogStickCanvasSemantics(
                            stickTitle = stickTitle,
                            roleLabel = roleLabel,
                            axisX = axisX,
                            axisY = axisY,
                        ),
                    ),
            ) {
                val r = size.minDimension / 2f
                val center = Offset(size.width / 2f, size.height / 2f)
                drawCircle(color = socketBg, radius = r, center = center)
                drawCircle(color = ringStroke, radius = r - 1.dp.toPx(), center = center, style = Stroke(1.5.dp.toPx()))
                val maxTravel = r * 0.48f
                val puckCenter = Offset(center.x + animX * maxTravel, center.y + animY * maxTravel)
                drawCircle(color = puckColor, radius = r * 0.42f, center = puckCenter)
            }

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = stickTitle,
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Bold,
                    color = cs.onSurface,
                    maxLines = 1,
                )
                Text(
                    text = roleLabel,
                    style = MaterialTheme.typography.labelSmall,
                    color = cs.primary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                PadNodeButton(
                    spec = clickSpec,
                    boundAction = boundClickAction,
                    pressed = clickPressed,
                    selected = clickSelected,
                    onClick = onClickStickButton,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

/**
 * Dialog opened when the user taps any physical button on the Visual Controller Diagram:
 * shows every categorized Second Life in-world action so users can bind with 1 tap (or clear).
 */
@Composable
fun AssignGamepadButtonDialog(
    buttonSpec: GamepadButtonSpec,
    config: InputConfig,
    onBindAction: (WorldAction?) -> Unit,
    onDismiss: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val currentAction = config.actionForGamepadButton(buttonSpec.keyCode)
    var categoryFilter by remember { mutableStateOf<ActionCategory?>(null) }

    val filteredActions = remember(categoryFilter) {
        if (categoryFilter == null) {
            WorldAction.entries
        } else {
            WorldAction.entries.filter { it.category == categoryFilter }
        }
    }

    ThemedDialog(
        title = stringResource(R.string.settings_controller_mapping_dia_bind, buttonSpec.fullName),
        subtitle = stringResource(
            R.string.settings_controller_mapping_dia_sl_default_current,
            buttonSpec.secondLifeHint,
            currentAction?.let { stringResource(it.labelRes) }
                ?: stringResource(R.string.settings_controller_mapping_unbound),
        ),
        onDismissRequest = onDismiss,
        scrollableBody = false,
        dismissButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (currentAction != null) {
                    ThemedButton(
                        onClick = { onBindAction(null) },
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("assign_pad_unbind"),
                        variant = ThemedButtonVariant.TEXT,
                    ) { Text(stringResource(R.string.settings_controller_mapping_dia_unbind)) }
                }
                ThemedButton(
                    onClick = onDismiss,
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("assign_pad_cancel"),
                    variant = ThemedButtonVariant.TEXT,
                ) { Text(stringResource(R.string.settings_cache_settings_cancel)) }
            }
        },
        confirmButton = {
            ThemedButton(
                onClick = {
                    val defaultAction = GamepadPreset.SL_STANDARD.bindings.entries
                        .firstOrNull { it.value == buttonSpec.keyCode }?.key
                    onBindAction(defaultAction)
                },
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("assign_pad_sl_default"),
                variant = ThemedButtonVariant.OUTLINED,
            ) {
                Icon(Icons.Filled.Restore, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text(stringResource(R.string.settings_controller_mapping_dia_sl_default))
            }
        },
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            ThemedFlowActionRow(
                modifier = Modifier.selectableGroup(),
                horizontalSpacing = 6.dp,
            ) {
                ThemedChip(
                    selected = categoryFilter == null,
                    onClick = { categoryFilter = null },
                    label = { Text(stringResource(R.string.settings_controller_mapping_dia_all)) },
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                )
                for (cat in ActionCategory.entries) {
                    ThemedChip(
                        selected = categoryFilter == cat,
                        onClick = { categoryFilter = cat },
                        label = { Text(stringResource(cat.labelRes)) },
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                    )
                }
            }

            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 320.dp)
                    .selectableGroup(),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                items(filteredActions, key = { it.name }) { action ->
                    val existingButton = config.gamepadBindings[action] ?: 0
                    val catLabel = stringResource(action.category.labelRes)
                    val existingNote = when {
                        action == currentAction -> "Currently bound to ${buttonSpec.shortGlyph}"
                        existingButton != 0 -> "$catLabel · Currently on ${KeyChord.gamepadButtonLabel(existingButton)} (will reassign)"
                        else -> "$catLabel · Unbound"
                    }
                    ThemedRadioRow(
                        title = stringResource(action.labelRes),
                        summary = existingNote,
                        selected = action == currentAction,
                        onClick = {
                            onBindAction(action)
                        },
                        modifier = Modifier.testTag("assign_pad_action_${action.name.lowercase()}"),
                    )
                }
            }
        }
    }
}

/**
 * Interactive visual picker grid embedded inside the Action -> Gamepad Capture dialog so
 * users can either press a button on a physical controller OR tap any button visually.
 */
@Composable
fun VisualGamepadButtonPickerGrid(
    action: WorldAction,
    config: InputConfig,
    pressedButtons: Set<Int>,
    onPickButtonCode: (Int) -> Unit,
    modifier: Modifier = Modifier,
    onButtonFocusChanged: ((Int, Boolean) -> Unit)? = null,
) {
    val cs = MaterialTheme.colorScheme
    val currentCode = config.gamepadBindings[action] ?: 0
    val rows = remember {
        listOf(
            listOf(
                KeyEvent.KEYCODE_BUTTON_A,
                KeyEvent.KEYCODE_BUTTON_B,
                KeyEvent.KEYCODE_BUTTON_X,
                KeyEvent.KEYCODE_BUTTON_Y,
            ),
            listOf(
                KeyEvent.KEYCODE_BUTTON_L1,
                KeyEvent.KEYCODE_BUTTON_R1,
                KeyEvent.KEYCODE_BUTTON_L2,
                KeyEvent.KEYCODE_BUTTON_R2,
            ),
            listOf(
                KeyEvent.KEYCODE_DPAD_UP,
                KeyEvent.KEYCODE_DPAD_DOWN,
                KeyEvent.KEYCODE_DPAD_LEFT,
                KeyEvent.KEYCODE_DPAD_RIGHT,
            ),
            listOf(
                KeyEvent.KEYCODE_BUTTON_THUMBL,
                KeyEvent.KEYCODE_BUTTON_THUMBR,
                KeyEvent.KEYCODE_BUTTON_SELECT,
                KeyEvent.KEYCODE_BUTTON_START,
            ),
        )
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .selectableGroup(),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            text = stringResource(R.string.settings_controller_mapping_dia_or_tap_a_physical_controller),
            style = MaterialTheme.typography.labelSmall,
            color = cs.onSurfaceVariant,
        )
        for (rowCodes in rows) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                for (code in rowCodes) {
                    val spec = GamepadButtonCatalog.byKeyCode(code) ?: continue
                    val owner = config.actionForGamepadButton(code)
                    val isCurrent = currentCode == code
                    val isPressed = code in pressedButtons
                    ThemedHudChip(
                        label = spec.shortGlyph,
                        onClick = { onPickButtonCode(code) },
                        selected = isCurrent || isPressed,
                        role = Role.RadioButton,
                        accent = if (isPressed) {
                            cs.primary
                        } else if (owner != null && owner != action) {
                            cs.tertiary
                        } else {
                            cs.secondary
                        },
                        modifier = Modifier
                            .weight(1f)
                            .defaultMinSize(minHeight = 48.dp)
                            .onFocusChanged { onButtonFocusChanged?.invoke(code, it.isFocused) }
                            .semantics {
                                contentDescription = ControllerMappingAccessibility.pickerChipContentDescription(spec, owner)
                            }
                            .testTag("visual_pick_pad_$code"),
                    )
                }
            }
        }
    }
}
