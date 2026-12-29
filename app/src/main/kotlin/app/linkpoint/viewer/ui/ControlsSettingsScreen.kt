package app.linkpoint.viewer.ui

import android.view.KeyEvent
import android.view.View
import android.view.ViewParent
import android.view.Window
import androidx.annotation.StringRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Gamepad
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogWindowProvider
import app.linkpoint.core.diagnostics.MouselookSelfVisibility
import app.linkpoint.viewer.R
import app.linkpoint.viewer.ViewerHost
import app.linkpoint.viewer.data.DoubleTapLandAction
import app.linkpoint.viewer.input.ActionCategory
import app.linkpoint.viewer.input.CapturedInput
import app.linkpoint.viewer.input.GamepadButtonCatalog
import app.linkpoint.viewer.input.InputConfig
import app.linkpoint.viewer.input.KeyChord
import app.linkpoint.viewer.input.WorldAction
import app.linkpoint.viewer.ui.components.LinkpointSnackbarHost
import app.linkpoint.viewer.ui.components.LocalSnackbarHostState
import app.linkpoint.viewer.ui.components.LocaleFormatters
import app.linkpoint.viewer.ui.components.ResponsiveLazyColumn
import app.linkpoint.viewer.ui.components.SkinSlider
import app.linkpoint.viewer.ui.components.ThemedButton
import app.linkpoint.viewer.ui.components.ThemedButtonVariant
import app.linkpoint.viewer.ui.components.ThemedChip
import app.linkpoint.viewer.ui.components.ThemedDialog
import app.linkpoint.viewer.ui.components.ThemedFlowActionRow
import app.linkpoint.viewer.ui.components.ThemedHudChip
import app.linkpoint.viewer.ui.components.ThemedIconButton
import app.linkpoint.viewer.ui.components.ThemedLabeledSlider
import app.linkpoint.viewer.ui.components.ThemedSectionTitle
import app.linkpoint.viewer.ui.components.ThemedSwitchRow
import app.linkpoint.viewer.ui.components.ThemedToolPanel
import app.linkpoint.viewer.ui.components.showUndoSnackbar
import app.linkpoint.viewer.wrapKeyInterceptingWindowCallback
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

private enum class ControlsSectionFilter(
    val label: String,
    @param:StringRes val labelRes: Int,
) {
    ALL("All", labelRes = R.string.enum_controls_section_filter_all),
    CONTROLLER("Visual Controller", labelRes = R.string.enum_controls_section_filter_controller),
    TUNING("Sensitivity & Axes", labelRes = R.string.enum_controls_section_filter_tuning),
    BINDINGS("Action List", labelRes = R.string.enum_controls_section_filter_bindings),
}

private sealed class CaptureTarget {
    data class KeyboardSlot(
        val action: WorldAction,
        val slot: Int,
    ) : CaptureTarget()

    data class GamepadSlot(
        val action: WorldAction,
    ) : CaptureTarget()
}

private data class PendingConflict(
    val target: CaptureTarget,
    val captured: CapturedInput,
    val conflictingAction: WorldAction,
)

/**
 * Full-featured **Controls & Keybindings** screen for hardware keyboards (defaulting to standard
 * Second Life viewer controls) and Bluetooth/USB game controllers with an interactive visual mapper.
 */
@Composable
fun ControlsSettingsScreen(host: ViewerHost) {
    val config by host.worldInput.config.collectAsState()
    val doubleTapLandAction by host.doubleTapLandAction.collectAsState()
    val gamepads by host.worldInput.connectedGamepads.collectAsState()
    val gamepadLive by host.worldInput.gamepadLive.collectAsState()
    val mouselookSelfVisibility by host.mouselookSelfVisibility.collectAsState()
    val disableCameraConstraints by host.disableCameraConstraints.collectAsState()
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val hostSnack = LocalSnackbarHostState.current
    val fallbackSnack = remember { SnackbarHostState() }
    val snack = hostSnack ?: fallbackSnack
    var sectionFilter by rememberSaveable { mutableStateOf(ControlsSectionFilter.ALL) }
    var selectedPadButtonCode by remember { mutableStateOf<Int?>(null) }
    var captureTarget by remember { mutableStateOf<CaptureTarget?>(null) }
    var conflict by remember { mutableStateOf<PendingConflict?>(null) }

    DisposableEffect(host.worldInput) {
        host.worldInput.visualMapperActive = true
        host.worldInput.refreshConnectedGamepads()
        onDispose {
            host.worldInput.visualMapperActive = false
        }
    }

    fun applyCapturedKeyboardChord(
        target: CaptureTarget.KeyboardSlot,
        chord: KeyChord,
    ) {
        val existing = config.findKeyConflict(target.action, chord)
        if (existing != null) {
            conflict = PendingConflict(target, CapturedInput.Keyboard(chord), existing)
        } else {
            host.updateInputConfig(config.withKeyBinding(target.action, chord, target.slot))
        }
        captureTarget = null
    }

    fun applyCapturedGamepadButton(
        target: CaptureTarget.GamepadSlot,
        buttonCode: Int,
    ) {
        val existing = config.findGamepadConflict(target.action, buttonCode)
        if (existing != null) {
            conflict = PendingConflict(target, CapturedInput.Gamepad(buttonCode), existing)
        } else {
            host.updateInputConfig(config.withGamepadBinding(target.action, buttonCode))
        }
        captureTarget = null
    }

    // Wire live hardware capture whenever a rebind dialog is open.
    DisposableEffect(captureTarget, config) {
        val target = captureTarget
        if (target != null) {
            host.worldInput.captureDialogButtonFocused = false
            host.worldInput.captureGamepadOnly = target is CaptureTarget.GamepadSlot
            host.worldInput.captureCancelListener = {
                captureTarget = null
            }
            host.worldInput.captureListener = { captured ->
                when (target) {
                    is CaptureTarget.KeyboardSlot -> {
                        if (captured is CapturedInput.Keyboard) {
                            applyCapturedKeyboardChord(target, captured.chord)
                        }
                    }

                    is CaptureTarget.GamepadSlot -> {
                        if (captured is CapturedInput.Gamepad) {
                            applyCapturedGamepadButton(target, captured.buttonCode)
                        }
                    }
                }
            }
        } else {
            host.worldInput.captureListener = null
            host.worldInput.captureCancelListener = null
            host.worldInput.captureDialogButtonFocused = false
            host.worldInput.captureGamepadOnly = false
        }
        onDispose {
            host.worldInput.captureListener = null
            host.worldInput.captureCancelListener = null
            host.worldInput.captureDialogButtonFocused = false
            host.worldInput.captureGamepadOnly = false
        }
    }

    val cs = MaterialTheme.colorScheme
    val showController = sectionFilter == ControlsSectionFilter.ALL || sectionFilter == ControlsSectionFilter.CONTROLLER
    val showTuning = sectionFilter == ControlsSectionFilter.ALL || sectionFilter == ControlsSectionFilter.TUNING
    val showBindings = sectionFilter == ControlsSectionFilter.ALL || sectionFilter == ControlsSectionFilter.BINDINGS

    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        ResponsiveLazyColumn(
            modifier = Modifier.fillMaxSize(),
            maxWidth = 760.dp,
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item(key = "controls_section_filter") {
                ThemedFlowActionRow(
                    modifier = Modifier.selectableGroup(),
                ) {
                    for (tab in ControlsSectionFilter.entries) {
                        ThemedChip(
                            selected = sectionFilter == tab,
                            onClick = { sectionFilter = tab },
                            label = { Text(stringResource(tab.labelRes)) },
                            modifier =
                            Modifier
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("controls_tab_${tab.name.lowercase()}"),
                        )
                    }
                }
            }

            item(key = "controls_device_status") {
                ThemedToolPanel(
                    title = stringResource(R.string.settings_controls_hardware_input_title),
                    subtitle =
                    if (gamepads.isEmpty()) {
                        stringResource(R.string.settings_controls_hardware_input_no_gamepad)
                    } else {
                        stringResource(
                            R.string.settings_controls_hardware_input_connected,
                            gamepads.joinToString(", "),
                        )
                    },
                    headerActions = {
                        ThemedIconButton(
                            onClick = { host.worldInput.refreshConnectedGamepads() },
                            modifier =
                            Modifier
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .testTag("controls_refresh_gamepads"),
                        ) {
                            Icon(Icons.Filled.Refresh, contentDescription = stringResource(R.string.settings_controls_scan_controllers_cd))
                        }
                    },
                ) {
                    val onOffState = stringResource(R.string.world_always_run_state_on) to stringResource(R.string.world_always_run_state_off)
                    ThemedSwitchRow(
                        title = stringResource(R.string.settings_controls_settings_hardware_keyboard_sl_standard),
                        summary = stringResource(R.string.settings_controls_settings_wasd_arrows_move_shift_a),
                        checked = config.keyboardEnabled,
                        onCheckedChange = { host.updateInputConfig(config.copy(keyboardEnabled = it)) },
                        leadingContent = {
                            Icon(Icons.Filled.Keyboard, contentDescription = null, tint = cs.primary)
                        },
                        modifier = Modifier
                            .semantics(mergeDescendants = true) { stateDescription = if (config.keyboardEnabled) onOffState.first else onOffState.second }
                            .testTag("controls_keyboard_toggle"),
                    )

                    HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.5f))

                    ThemedSwitchRow(
                        title = stringResource(
                            R.string.settings_controls_settings_game_controller_second_life_twin,
                        ),
                        summary = stringResource(R.string.settings_controls_settings_left_stick_moves_right_stick),
                        checked = config.gamepadEnabled,
                        onCheckedChange = { host.updateInputConfig(config.copy(gamepadEnabled = it)) },
                        leadingContent = {
                            Icon(Icons.Filled.Gamepad, contentDescription = null, tint = cs.secondary)
                        },
                        modifier = Modifier
                            .semantics(mergeDescendants = true) { stateDescription = if (config.gamepadEnabled) onOffState.first else onOffState.second }
                            .testTag("controls_gamepad_toggle"),
                    )
                }
            }

            item(key = "controls_double_tap_land") {
                ThemedToolPanel(
                    title = stringResource(R.string.world_quick_prefs_double_tap_land_section),
                    subtitle = stringResource(R.string.world_quick_prefs_double_tap_land_summary),
                ) {
                    ThemedFlowActionRow(
                        modifier =
                        Modifier
                            .fillMaxWidth()
                            .selectableGroup(),
                    ) {
                        for (action in DoubleTapLandAction.entries) {
                            ThemedChip(
                                selected = doubleTapLandAction == action,
                                onClick = { host.setDoubleTapLandAction(action) },
                                label = { Text(stringResource(action.labelRes)) },
                                modifier =
                                Modifier
                                    .defaultMinSize(minHeight = 48.dp)
                                    .testTag("controls_double_tap_land_${action.name.lowercase()}"),
                            )
                        }
                    }
                }
            }

            if (showController) {
                item(key = "controls_visual_gamepad") {
                    VisualGameControllerPanel(
                        config = config,
                        connectedGamepads = gamepads,
                        liveState = gamepadLive,
                        selectedButtonCode = selectedPadButtonCode,
                        onSelectButton = { buttonCode -> selectedPadButtonCode = buttonCode },
                        onApplyPreset = { preset -> host.updateInputConfig(config.withGamepadPreset(preset)) },
                        onChangeLeftStickMode = { mode -> host.updateInputConfig(config.copy(leftStickMode = mode)) },
                        onClearAllGamepad = {
                            val previousConfig = config
                            host.updateInputConfig(
                                config.copy(gamepadBindings = WorldAction.entries.associateWith { 0 }),
                            )
                            val msg = ctx.getString(R.string.settings_controls_clear_pad_undo)
                            val undoLabel = ctx.getString(R.string.shell_undo_action)
                            scope.launch {
                                showUndoSnackbar(snack, msg, undoLabel) {
                                    host.updateInputConfig(previousConfig)
                                }
                            }
                        },
                    )
                }
            }

            if (showTuning) {
                item(key = "controls_tuning") {
                    ThemedToolPanel(title = stringResource(R.string.settings_controls_sensitivity_axes_title)) {
                        val deadzonePct = (config.stickDeadzone * 100f).roundToInt()
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(
                                stringResource(R.string.settings_controls_settings_stick_deadzone, deadzonePct),
                                style = MaterialTheme.typography.labelMedium,
                                modifier = Modifier.clearAndSetSemantics {},
                            )
                            ThemedLabeledSlider(
                                label = stringResource(R.string.settings_controls_stick_deadzone),
                                value = config.stickDeadzone,
                                onValueChange = { host.updateInputConfig(config.copy(stickDeadzone = it)) },
                                valueRange = 0.04f..0.40f,
                                valueFormatter = { "$deadzonePct%" },
                                showHeader = false,
                                sliderModifier = Modifier.testTag("controls_deadzone_slider"),
                            )
                        }

                        val sensitivityFormatted = stringResource(R.string.settings_controls_unit_multiplier, LocaleFormatters.formatDecimal(config.lookSensitivity, decimals = 2))
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(
                                stringResource(
                                    R.string.settings_controls_settings_camera_look_sensitivity,
                                    sensitivityFormatted,
                                ),
                                style = MaterialTheme.typography.labelMedium,
                                modifier = Modifier.clearAndSetSemantics {},
                            )
                            ThemedLabeledSlider(
                                label = stringResource(R.string.settings_controls_camera_look_sensitivity),
                                value = config.lookSensitivity,
                                onValueChange = { host.updateInputConfig(config.copy(lookSensitivity = it)) },
                                valueRange = 0.25f..2.5f,
                                valueFormatter = { sensitivityFormatted },
                                showHeader = false,
                                sliderModifier = Modifier.testTag("controls_sensitivity_slider"),
                            )
                        }

                        val turnSpeedFormatted = stringResource(R.string.settings_controls_unit_rad_per_sec, LocaleFormatters.formatDecimal(config.turnSpeedRadPerSec, decimals = 1))
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(
                                stringResource(
                                    R.string.settings_controls_settings_keyboard_stick_turn_speed,
                                    turnSpeedFormatted,
                                ),
                                style = MaterialTheme.typography.labelMedium,
                                modifier = Modifier.clearAndSetSemantics {},
                            )
                            ThemedLabeledSlider(
                                label = stringResource(R.string.settings_controls_keyboard_turn_speed),
                                value = config.turnSpeedRadPerSec,
                                onValueChange = { host.updateInputConfig(config.copy(turnSpeedRadPerSec = it)) },
                                valueRange = 0.8f..4.0f,
                                valueFormatter = { turnSpeedFormatted },
                                showHeader = false,
                                sliderModifier = Modifier.testTag("controls_turn_speed_slider"),
                            )
                        }

                        val onOffState = stringResource(R.string.world_always_run_state_on) to stringResource(R.string.world_always_run_state_off)
                        ThemedSwitchRow(
                            title = stringResource(R.string.settings_controls_settings_invert_look_y_pitch),
                            checked = config.invertLookY,
                            onCheckedChange = { host.updateInputConfig(config.copy(invertLookY = it)) },
                            modifier = Modifier
                                .semantics(mergeDescendants = true) { stateDescription = if (config.invertLookY) onOffState.first else onOffState.second }
                                .testTag("controls_invert_y_toggle"),
                        )

                        ThemedSwitchRow(
                            title = stringResource(R.string.settings_controls_settings_invert_look_x_yaw),
                            checked = config.invertLookX,
                            onCheckedChange = { host.updateInputConfig(config.copy(invertLookX = it)) },
                            modifier = Modifier
                                .semantics(mergeDescendants = true) { stateDescription = if (config.invertLookX) onOffState.first else onOffState.second }
                                .testTag("controls_invert_x_toggle"),
                        )

                        ThemedSwitchRow(
                            title = stringResource(R.string.world_quick_prefs_disable_camera_constraints_title),
                            summary = stringResource(R.string.world_quick_prefs_disable_camera_constraints_summary),
                            checked = disableCameraConstraints,
                            onCheckedChange = host::setDisableCameraConstraints,
                            modifier = Modifier
                                .semantics(mergeDescendants = true) { stateDescription = if (disableCameraConstraints) onOffState.first else onOffState.second }
                                .testTag("controls_disable_camera_constraints_toggle"),
                        )

                        HorizontalDivider(color = cs.outlineVariant)

                        MouselookVisibilitySelector(
                            selected = mouselookSelfVisibility,
                            onSelect = host::setMouselookSelfVisibility,
                            testTagPrefix = "controls_mouselook_visibility",
                        )
                    }
                }
            }

            if (showBindings) {
                item(key = "controls_reset_bar") {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            stringResource(R.string.settings_controls_settings_tap_any_key_or_controller),
                            style = MaterialTheme.typography.labelSmall,
                            color = cs.onSurfaceVariant,
                        )
                        ThemedButton(
                            onClick = {
                                val previousConfig = config
                                host.updateInputConfig(InputConfig.DEFAULT)
                                val msg = ctx.getString(R.string.settings_controls_reset_defaults_undo)
                                val undoLabel = ctx.getString(R.string.shell_undo_action)
                                scope.launch {
                                    showUndoSnackbar(snack, msg, undoLabel) {
                                        host.updateInputConfig(previousConfig)
                                    }
                                }
                            },
                            modifier =
                            Modifier
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("controls_reset_defaults_button"),
                            variant = ThemedButtonVariant.OUTLINED,
                        ) {
                            Icon(Icons.Filled.Restore, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(stringResource(R.string.settings_controls_settings_reset_sl_defaults))
                        }
                    }
                }

                for (cat in ActionCategory.entries) {
                    item(key = "cat_${cat.name}") {
                        ThemedSectionTitle(stringResource(cat.labelRes), modifier = Modifier.padding(top = 6.dp))
                    }
                    val actionsInCat = WorldAction.entries.filter { it.category == cat }
                    items(actionsInCat, key = { it.name }) { action ->
                        val chords = config.keyBindings[action].orEmpty()
                        val gpCode = config.gamepadBindings[action] ?: 0
                        BindingRow(
                            action = action,
                            primaryKey = chords.getOrNull(0),
                            secondaryKey = chords.getOrNull(1),
                            gamepadCode = gpCode,
                            onEditPrimary = { captureTarget = CaptureTarget.KeyboardSlot(action, 0) },
                            onEditSecondary = { captureTarget = CaptureTarget.KeyboardSlot(action, 1) },
                            onEditGamepad = { captureTarget = CaptureTarget.GamepadSlot(action) },
                        )
                    }
                }
            }

            item(key = "controls_bottom_spacer") { Spacer(Modifier.height(24.dp)) }
        }
        if (hostSnack == null) {
            LinkpointSnackbarHost(
                hostState = fallbackSnack,
                modifier = Modifier.align(Alignment.BottomCenter),
            )
        }
    }

    // Visual controller hotspot -> action assignment dialog
    val activePadCode = selectedPadButtonCode
    val activePadSpec = activePadCode?.let { GamepadButtonCatalog.byKeyCode(it) }
    if (activePadSpec != null) {
        AssignGamepadButtonDialog(
            buttonSpec = activePadSpec,
            config = config,
            onBindAction = { chosenAction ->
                host.updateInputConfig(config.withGamepadButtonMapped(activePadSpec.keyCode, chosenAction))
                selectedPadButtonCode = null
            },
            onDismiss = { selectedPadButtonCode = null },
        )
    }

    // Live hardware key/button capture modal (Escape/Back cancels; Tab navigates buttons)
    val activeCapture = captureTarget
    if (activeCapture != null) {
        val focusedButtons = remember(activeCapture) { HashSet<String>() }

        fun trackButtonFocus(
            buttonId: String,
            focused: Boolean,
        ) {
            if (focused) focusedButtons.add(buttonId) else focusedButtons.remove(buttonId)
            host.worldInput.captureDialogButtonFocused = focusedButtons.isNotEmpty()
        }

        val actionLabel =
            when (activeCapture) {
                is CaptureTarget.KeyboardSlot -> {
                    val slotLabel = if (activeCapture.slot == 0) "Primary" else "Alt"
                    "${stringResource(activeCapture.action.labelRes)} ($slotLabel Key)"
                }

                is CaptureTarget.GamepadSlot -> {
                    "${stringResource(activeCapture.action.labelRes)} (Controller Button)"
                }
            }
        val prompt =
            when (activeCapture) {
                is CaptureTarget.KeyboardSlot -> {
                    "Press any hardware key or modifier chord (Ctrl / Alt / Shift + Key). " +
                        "Press Esc to cancel or Tab to navigate dialog actions."
                }

                is CaptureTarget.GamepadSlot -> {
                    "Press any button on your Bluetooth or USB controller, " +
                        "or pick a button visually below."
                }
            }
        ThemedDialog(
            title = stringResource(R.string.settings_controls_settings_rebind, actionLabel),
            onDismissRequest = { captureTarget = null },
            dismissButton = {
                ThemedButton(
                    onClick = {
                        when (activeCapture) {
                            is CaptureTarget.KeyboardSlot -> {
                                host.updateInputConfig(
                                    config.withKeyBinding(activeCapture.action, null, activeCapture.slot),
                                )
                            }

                            is CaptureTarget.GamepadSlot -> {
                                host.updateInputConfig(
                                    config.withGamepadBinding(activeCapture.action, 0),
                                )
                            }
                        }
                        captureTarget = null
                    },
                    modifier =
                    Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .onFocusChanged { trackButtonFocus("clear", it.isFocused) }
                        .testTag("controls_capture_clear"),
                    variant = ThemedButtonVariant.TEXT,
                ) { Text(stringResource(R.string.settings_controls_settings_clear_binding)) }
            },
            confirmButton = {
                ThemedButton(
                    onClick = { captureTarget = null },
                    modifier =
                    Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .onFocusChanged { trackButtonFocus("cancel", it.isFocused) }
                        .testTag("controls_capture_cancel"),
                    variant = ThemedButtonVariant.TEXT,
                ) { Text(stringResource(R.string.settings_cache_settings_cancel)) }
            },
        ) {
            val dialogView = LocalView.current
            val dialogWindow = remember(dialogView) { findDialogWindow(dialogView) }
            DisposableEffect(dialogWindow, host.worldInput) {
                val baseCallback = dialogWindow?.callback
                if (dialogWindow == null || baseCallback == null) {
                    onDispose { }
                } else {
                    val wrappedCallback =
                        wrapKeyInterceptingWindowCallback(
                            baseCallback = baseCallback,
                            onGenericMotionEvent = host.worldInput::onGenericMotionEvent,
                            onKeyEvent = host.worldInput::onKeyEvent,
                        )
                    dialogWindow.callback = wrappedCallback
                    onDispose {
                        if (dialogWindow.callback === wrappedCallback) {
                            dialogWindow.callback = baseCallback
                        }
                    }
                }
            }
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(prompt, style = MaterialTheme.typography.bodyMedium)
                Text(
                    stringResource(R.string.settings_controls_settings_listening_for_hardware_input),
                    style = MaterialTheme.typography.labelMedium,
                    color = cs.primary,
                )
                if (activeCapture is CaptureTarget.KeyboardSlot) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        ThemedButton(
                            onClick = {
                                applyCapturedKeyboardChord(
                                    activeCapture,
                                    KeyChord(KeyEvent.KEYCODE_ESCAPE),
                                )
                            },
                            modifier =
                            Modifier
                                .defaultMinSize(minHeight = 48.dp)
                                .onFocusChanged { trackButtonFocus("bind_esc", it.isFocused) }
                                .testTag("controls_capture_bind_esc"),
                            variant = ThemedButtonVariant.OUTLINED,
                        ) { Text(stringResource(R.string.settings_controls_settings_bind_esc)) }
                        ThemedButton(
                            onClick = { applyCapturedKeyboardChord(activeCapture, KeyChord(KeyEvent.KEYCODE_TAB)) },
                            modifier =
                            Modifier
                                .defaultMinSize(minHeight = 48.dp)
                                .onFocusChanged { trackButtonFocus("bind_tab", it.isFocused) }
                                .testTag("controls_capture_bind_tab"),
                            variant = ThemedButtonVariant.OUTLINED,
                        ) { Text(stringResource(R.string.settings_controls_settings_bind_tab)) }
                    }
                } else if (activeCapture is CaptureTarget.GamepadSlot) {
                    VisualGamepadButtonPickerGrid(
                        action = activeCapture.action,
                        config = config,
                        pressedButtons = gamepadLive.pressedButtons,
                        onPickButtonCode = { code -> applyCapturedGamepadButton(activeCapture, code) },
                        onButtonFocusChanged = { code, focused -> trackButtonFocus("visual_pick_pad_$code", focused) },
                    )
                }
            }
        }
    }

    // Binding conflict resolution dialog (Overwrite / Cancel)
    val activeConflict = conflict
    if (activeConflict != null) {
        val inputDesc =
            when (val c = activeConflict.captured) {
                is CapturedInput.Keyboard -> c.chord.displayLabel()
                is CapturedInput.Gamepad -> KeyChord.gamepadButtonLabel(c.buttonCode)
            }
        ThemedDialog(
            title = stringResource(R.string.settings_controls_settings_binding_conflict),
            onDismissRequest = { conflict = null },
            dismissButton = {
                ThemedButton(
                    onClick = { conflict = null },
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                    variant = ThemedButtonVariant.TEXT,
                ) { Text(stringResource(R.string.settings_cache_settings_cancel)) }
            },
            confirmButton = {
                ThemedButton(
                    onClick = {
                        when (val t = activeConflict.target) {
                            is CaptureTarget.KeyboardSlot -> {
                                val chord = (activeConflict.captured as CapturedInput.Keyboard).chord
                                host.updateInputConfig(
                                    config.withKeyBinding(t.action, chord, t.slot, replaceConflict = true),
                                )
                            }

                            is CaptureTarget.GamepadSlot -> {
                                val btn = (activeConflict.captured as CapturedInput.Gamepad).buttonCode
                                host.updateInputConfig(config.withGamepadBinding(t.action, btn, replaceConflict = true))
                            }
                        }
                        conflict = null
                    },
                    modifier =
                    Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("controls_conflict_overwrite"),
                ) { Text(stringResource(R.string.settings_controls_settings_overwrite)) }
            },
        ) {
            Text(
                stringResource(
                    R.string.settings_controls_settings_is_already_assigned_to_reassign,
                    inputDesc,
                    stringResource(activeConflict.conflictingAction.labelRes),
                ),
                style = MaterialTheme.typography.bodyMedium,
            )
        }
    }
}

@Composable
private fun BindingRow(
    action: WorldAction,
    primaryKey: KeyChord?,
    secondaryKey: KeyChord?,
    gamepadCode: Int,
    onEditPrimary: () -> Unit,
    onEditSecondary: () -> Unit,
    onEditGamepad: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val unboundLabel = stringResource(R.string.settings_controls_binding_unbound)
    val boundLabel = stringResource(R.string.settings_controls_binding_bound)
    val primaryVisibleLabel = primaryKey?.displayLabel() ?: unboundLabel
    val secondaryVisibleLabel = secondaryKey?.displayLabel() ?: stringResource(R.string.settings_controls_binding_add_alt)
    val gamepadVisibleLabel = if (gamepadCode != 0) KeyChord.gamepadButtonLabel(gamepadCode) else stringResource(R.string.settings_controls_binding_pad_none)
    val primaryState = if (primaryKey != null) boundLabel else unboundLabel
    val secondaryState = if (secondaryKey != null) boundLabel else unboundLabel
    val gamepadState = if (gamepadCode != 0) boundLabel else unboundLabel

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.small,
        color = cs.surfaceContainerLow,
        border = BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.55f)),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            val actionText = stringResource(action.labelRes)
            Text(
                text = actionText,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.clearAndSetSemantics {},
            )
            val primaryKeyCd = stringResource(R.string.settings_controls_primary_key_cd, primaryVisibleLabel, actionText)
            val alternateKeyCd = stringResource(R.string.settings_controls_alternate_key_cd, secondaryVisibleLabel, actionText)
            val gamepadButtonCd = stringResource(R.string.settings_controls_gamepad_button_cd, gamepadVisibleLabel, actionText)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ThemedHudChip(
                    label = primaryVisibleLabel,
                    onClick = onEditPrimary,
                    icon = Icons.Filled.Keyboard,
                    active = primaryKey != null,
                    stateDescription = primaryState,
                    modifier = run {
                        val rebindPrimaryLabel = stringResource(R.string.settings_controls_rebind_primary_action, actionText)
                        Modifier
                            .weight(1f)
                            .defaultMinSize(minHeight = 48.dp)
                            .clearAndSetSemantics {
                                contentDescription = primaryKeyCd
                                stateDescription = primaryState
                                role = Role.Button
                                onClick(label = rebindPrimaryLabel) {
                                    onEditPrimary()
                                    true
                                }
                            }.testTag("bind_key_primary_${action.name.lowercase()}")
                    },
                )
                ThemedHudChip(
                    label = secondaryVisibleLabel,
                    onClick = onEditSecondary,
                    active = secondaryKey != null,
                    stateDescription = secondaryState,
                    modifier = run {
                        val rebindAlternateLabel = stringResource(R.string.settings_controls_rebind_alternate_action, actionText)
                        Modifier
                            .weight(0.85f)
                            .defaultMinSize(minHeight = 48.dp)
                            .clearAndSetSemantics {
                                contentDescription = alternateKeyCd
                                stateDescription = secondaryState
                                role = Role.Button
                                onClick(label = rebindAlternateLabel) {
                                    onEditSecondary()
                                    true
                                }
                            }.testTag("bind_key_secondary_${action.name.lowercase()}")
                    },
                )
                ThemedHudChip(
                    label = gamepadVisibleLabel,
                    onClick = onEditGamepad,
                    icon = Icons.Filled.Gamepad,
                    active = gamepadCode != 0,
                    stateDescription = gamepadState,
                    accent = cs.secondary,
                    modifier = run {
                        val rebindControllerLabel = stringResource(R.string.settings_controls_rebind_controller_action, actionText)
                        Modifier
                            .weight(0.95f)
                            .defaultMinSize(minHeight = 48.dp)
                            .clearAndSetSemantics {
                                contentDescription = gamepadButtonCd
                                stateDescription = gamepadState
                                role = Role.Button
                                onClick(label = rebindControllerLabel) {
                                    onEditGamepad()
                                    true
                                }
                            }.testTag("bind_gamepad_${action.name.lowercase()}")
                    },
                )
            }
        }
    }
}

@Composable
internal fun MouselookVisibilitySelector(
    selected: MouselookSelfVisibility,
    onSelect: (MouselookSelfVisibility) -> Unit,
    testTagPrefix: String,
) {
    val cs = MaterialTheme.colorScheme
    val summaryRes = when (selected) {
        MouselookSelfVisibility.HIDE_ALL -> R.string.settings_mouselook_self_visibility_summary_hide_all
        MouselookSelfVisibility.HIDE_HEAD_ONLY -> R.string.settings_mouselook_self_visibility_summary_hide_head_only
        MouselookSelfVisibility.SHOW_ALL -> R.string.settings_mouselook_self_visibility_summary_show_all
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag(testTagPrefix),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            text = stringResource(R.string.settings_mouselook_self_visibility_title),
            style = MaterialTheme.typography.titleSmall,
            color = cs.onSurface,
        )
        Text(
            text = stringResource(summaryRes),
            style = MaterialTheme.typography.bodySmall,
            color = cs.onSurfaceVariant,
        )
        ThemedFlowActionRow(
            modifier = Modifier
                .fillMaxWidth()
                .selectableGroup(),
        ) {
            for (mode in MouselookSelfVisibility.entries) {
                val labelRes = when (mode) {
                    MouselookSelfVisibility.HIDE_ALL -> R.string.settings_mouselook_self_visibility_hide_all
                    MouselookSelfVisibility.HIDE_HEAD_ONLY -> R.string.settings_mouselook_self_visibility_hide_head_only
                    MouselookSelfVisibility.SHOW_ALL -> R.string.settings_mouselook_self_visibility_show_all
                }
                ThemedChip(
                    selected = selected == mode,
                    onClick = { onSelect(mode) },
                    label = { Text(stringResource(labelRes)) },
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("${testTagPrefix}_${mode.storageKey}"),
                )
            }
        }
    }
}

private fun findDialogWindow(view: View): Window? {
    var current: ViewParent? = view.parent
    while (current != null) {
        if (current is DialogWindowProvider) return current.window
        current = current.parent
    }
    return null
}
