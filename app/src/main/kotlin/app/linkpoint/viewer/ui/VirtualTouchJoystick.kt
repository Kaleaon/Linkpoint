package app.linkpoint.viewer.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.SemanticsPropertyReceiver
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.linkpoint.viewer.R
import app.linkpoint.viewer.data.JoystickHorizontalMode
import app.linkpoint.viewer.theme.ColorContrast
import app.linkpoint.viewer.theme.LinkpointColors
import app.linkpoint.viewer.theme.LocalLinkpoint
import app.linkpoint.viewer.theme.LocalLinkpointLayout
import app.linkpoint.viewer.ui.components.HapticEffect
import app.linkpoint.viewer.ui.components.linkpointFocusable
import app.linkpoint.viewer.ui.components.rememberHapticPerformer
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.hypot

/** Resolved analog & digital movement state produced by [VirtualTouchJoystick]. */
data class TouchJoystickState(
    val forwardDir: Int = 0,
    val strafeDir: Int = 0,
    val turnRate: Float = 0f,
    val runDetent: Boolean = false,
    val active: Boolean = false,
) {
    companion object {
        val NEUTRAL = TouchJoystickState()
    }
}

/** Pure, JVM-testable radial math translating touch displacement into movement & steering axes. */
object VirtualJoystickMath {
    const val DEFAULT_DEADZONE: Float = 0.18f
    const val DEFAULT_RUN_THRESHOLD: Float = 0.82f

    /** Visual run-detent guide ring radius matching the physical run-detent trigger threshold. */
    fun runRingRadiusPx(
        maxRadiusPx: Float,
        runThreshold: Float = DEFAULT_RUN_THRESHOLD,
    ): Float = maxRadiusPx * runThreshold

    fun resolve(
        dxPx: Float,
        dyPx: Float,
        maxRadiusPx: Float,
        horizontalMode: JoystickHorizontalMode,
        deadzone: Float = DEFAULT_DEADZONE,
        runThreshold: Float = DEFAULT_RUN_THRESHOLD,
    ): Pair<TouchJoystickState, Pair<Float, Float>> {
        if (maxRadiusPx <= 0.001f) return TouchJoystickState.NEUTRAL to (0f to 0f)
        val dist = hypot(dxPx.toDouble(), dyPx.toDouble()).toFloat()
        val clampedDist = dist.coerceAtMost(maxRadiusPx)
        val scale = if (dist > 0.001f) clampedDist / dist else 0f
        val cx = dxPx * scale
        val cy = dyPx * scale
        val normX = (cx / maxRadiusPx).coerceIn(-1f, 1f)
        // Screen Y increases downward, so up = positive forward.
        val normY = (-cy / maxRadiusPx).coerceIn(-1f, 1f)
        val mag = (clampedDist / maxRadiusPx).coerceIn(0f, 1f)

        if (mag < deadzone) {
            return TouchJoystickState.NEUTRAL.copy(active = true) to (normX to normY)
        }

        val forwardDir = when {
            normY >= deadzone -> 1
            normY <= -deadzone -> -1
            else -> 0
        }
        val horizStrength = if (abs(normX) >= deadzone) {
            val shaped = ((abs(normX) - deadzone) / (1f - deadzone).coerceAtLeast(0.01f)).coerceIn(0f, 1f)
            if (normX > 0f) -shaped else shaped // positive turn = left (CCW), negative = right (CW)
        } else {
            0f
        }

        val strafeDir = if (horizontalMode == JoystickHorizontalMode.STRAFE) {
            when {
                normX <= -deadzone -> 1

                // strafe left
                normX >= deadzone -> -1

                // strafe right
                else -> 0
            }
        } else {
            0
        }
        val turnRate = if (horizontalMode == JoystickHorizontalMode.TURN) horizStrength else 0f
        val runDetent = mag >= runThreshold && (forwardDir != 0 || strafeDir != 0)

        return TouchJoystickState(
            forwardDir = forwardDir,
            strafeDir = strafeDir,
            turnRate = turnRate,
            runDetent = runDetent,
            active = true,
        ) to (normX to normY)
    }
}

/** Discrete movement directions supported by [VirtualTouchJoystick] keyboard and TalkBack actions. */
enum class JoystickDirection {
    FORWARD,
    BACKWARD,
    LEFT,
    RIGHT,
}

/** Localized TalkBack custom-action labels for [VirtualTouchJoystick]. */
data class VirtualJoystickActionLabels(
    val moveForward: String,
    val moveBackward: String,
    val turnLeft: String,
    val turnRight: String,
    val strafeLeft: String,
    val strafeRight: String,
    val switchToDpad: String,
)

/**
 * Pure, JVM-testable keyboard, focus-ring contrast, and TalkBack custom-action helper for
 * [VirtualTouchJoystick] (WCAG 2.2 SC 2.1.1, SC 2.4.7, SC 2.5.7, SC 4.1.2).
 */
object VirtualJoystickAccessibility {
    const val WALK_KNOB_MAGNITUDE: Float = 0.65f
    const val RUN_KNOB_MAGNITUDE: Float = 1.0f
    const val DEFAULT_STEP_PULSE_MS: Long = 350L

    fun directionForKey(key: Key): JoystickDirection? = when (key) {
        Key.DirectionUp, Key.W -> JoystickDirection.FORWARD
        Key.DirectionDown, Key.S -> JoystickDirection.BACKWARD
        Key.DirectionLeft, Key.A -> JoystickDirection.LEFT
        Key.DirectionRight, Key.D -> JoystickDirection.RIGHT
        else -> null
    }

    fun isShiftKey(key: Key): Boolean = key == Key.ShiftLeft || key == Key.ShiftRight

    fun resolveKeysState(
        pressedDirections: Set<JoystickDirection>,
        horizontalMode: JoystickHorizontalMode,
        shiftHeld: Boolean,
    ): Pair<TouchJoystickState, Pair<Float, Float>> {
        val forwardDir = (if (JoystickDirection.FORWARD in pressedDirections) 1 else 0) +
            (if (JoystickDirection.BACKWARD in pressedDirections) -1 else 0)
        // Positive horizontal axis = left (CCW turn / strafe left); negative = right (CW turn / strafe right).
        val horizDir = (if (JoystickDirection.LEFT in pressedDirections) 1 else 0) +
            (if (JoystickDirection.RIGHT in pressedDirections) -1 else 0)
        if (forwardDir == 0 && horizDir == 0) {
            return TouchJoystickState.NEUTRAL to (0f to 0f)
        }
        val strafeDir = if (horizontalMode == JoystickHorizontalMode.STRAFE) horizDir else 0
        val turnRate = if (horizontalMode == JoystickHorizontalMode.TURN) horizDir.toFloat() else 0f
        val runDetent = shiftHeld && (forwardDir != 0 || strafeDir != 0)
        val knobMag = if (runDetent) RUN_KNOB_MAGNITUDE else WALK_KNOB_MAGNITUDE
        val knobNormX = (-horizDir).toFloat() * knobMag
        val knobNormY = forwardDir.toFloat() * knobMag
        return TouchJoystickState(
            forwardDir = forwardDir,
            strafeDir = strafeDir,
            turnRate = turnRate,
            runDetent = runDetent,
            active = true,
        ) to (knobNormX to knobNormY)
    }

    fun handleJoystickKeyEvent(
        key: Key,
        type: KeyEventType,
        isShiftPressed: Boolean,
        pressedDirections: MutableSet<JoystickDirection>,
        horizontalMode: JoystickHorizontalMode,
        onStateResolved: (TouchJoystickState, Pair<Float, Float>) -> Unit,
    ): Boolean {
        val dir = directionForKey(key)
        if (dir != null) {
            return when (type) {
                KeyEventType.KeyDown -> {
                    pressedDirections += dir
                    val (state, knob) = resolveKeysState(pressedDirections, horizontalMode, isShiftPressed)
                    onStateResolved(state, knob)
                    true
                }

                KeyEventType.KeyUp -> {
                    pressedDirections -= dir
                    val (state, knob) = resolveKeysState(pressedDirections, horizontalMode, isShiftPressed)
                    onStateResolved(state, knob)
                    true
                }

                else -> false
            }
        }
        if (isShiftKey(key) && pressedDirections.isNotEmpty()) {
            return when (type) {
                KeyEventType.KeyDown -> {
                    val (state, knob) = resolveKeysState(pressedDirections, horizontalMode, shiftHeld = true)
                    onStateResolved(state, knob)
                    true
                }

                KeyEventType.KeyUp -> {
                    val (state, knob) = resolveKeysState(pressedDirections, horizontalMode, shiftHeld = false)
                    onStateResolved(state, knob)
                    true
                }

                else -> false
            }
        }
        return false
    }

    fun buildJoystickSemantics(
        contentDescription: String,
        stateDescription: String,
        horizontalMode: JoystickHorizontalMode,
        labels: VirtualJoystickActionLabels,
        onStepDirection: (JoystickDirection) -> Unit,
        onSwitchToDpad: (() -> Unit)? = null,
    ): SemanticsPropertyReceiver.() -> Unit = {
        this.contentDescription = contentDescription
        this.stateDescription = stateDescription
        customActions = buildList {
            add(
                CustomAccessibilityAction(labels.moveForward) {
                    onStepDirection(JoystickDirection.FORWARD)
                    true
                },
            )
            add(
                CustomAccessibilityAction(labels.moveBackward) {
                    onStepDirection(JoystickDirection.BACKWARD)
                    true
                },
            )
            if (horizontalMode == JoystickHorizontalMode.TURN) {
                add(
                    CustomAccessibilityAction(labels.turnLeft) {
                        onStepDirection(JoystickDirection.LEFT)
                        true
                    },
                )
                add(
                    CustomAccessibilityAction(labels.turnRight) {
                        onStepDirection(JoystickDirection.RIGHT)
                        true
                    },
                )
            } else {
                add(
                    CustomAccessibilityAction(labels.strafeLeft) {
                        onStepDirection(JoystickDirection.LEFT)
                        true
                    },
                )
                add(
                    CustomAccessibilityAction(labels.strafeRight) {
                        onStepDirection(JoystickDirection.RIGHT)
                        true
                    },
                )
            }
            if (onSwitchToDpad != null) {
                add(
                    CustomAccessibilityAction(labels.switchToDpad) {
                        onSwitchToDpad()
                        true
                    },
                )
            }
        }
    }

    fun resolveFocusRingColor(
        preferredFocusColor: Color,
        surface: Color,
    ): Color = ColorContrast.ensureMinContrast(
        fg = preferredFocusColor,
        bg = surface,
        minRatio = ColorContrast.WCAG_AA_CHROME,
    )
}

/**
 * Theme-faithful on-screen virtual analog thumbstick for one-handed 3D avatar movement.
 * Uses only `MaterialTheme.colorScheme`, `LocalLinkpointLook`, and `LocalLinkpointLayout` tokens so
 * it blends seamlessly across all palettes and layout packs while remaining operable via keyboard,
 * Switch Access, and TalkBack.
 */
@Composable
fun VirtualTouchJoystick(
    horizontalMode: JoystickHorizontalMode,
    onStateChanged: (TouchJoystickState) -> Unit,
    modifier: Modifier = Modifier,
    diameter: Dp = 136.dp,
    onDiscreteStep: ((JoystickDirection) -> Unit)? = null,
    onSwitchToDpad: (() -> Unit)? = null,
) {
    val cs = MaterialTheme.colorScheme
    val lp = LocalLinkpoint.current
    val layout = LocalLinkpointLayout.current
    val density = LocalDensity.current
    val windowInfo = LocalWindowInfo.current
    val scope = rememberCoroutineScope()
    val performHaptic = rememberHapticPerformer()
    val maxRadiusPx = with(density) { (diameter * 0.34f).toPx() }
    val currentHorizontalMode by rememberUpdatedState(horizontalMode)
    val currentMaxRadiusPx by rememberUpdatedState(maxRadiusPx)
    val currentOnStateChanged by rememberUpdatedState(onStateChanged)
    val currentOnDiscreteStep by rememberUpdatedState(onDiscreteStep)
    val currentOnSwitchToDpad by rememberUpdatedState(onSwitchToDpad)

    var knobNormX by remember { mutableFloatStateOf(0f) }
    var knobNormY by remember { mutableFloatStateOf(0f) }
    var isPressed by remember { mutableStateOf(false) }
    var isRunDetent by remember { mutableStateOf(false) }
    var isShiftHeld by remember { mutableStateOf(false) }
    val pressedDirections = remember { mutableSetOf<JoystickDirection>() }
    var stepPulseJob by remember { mutableStateOf<Job?>(null) }

    fun resetToNeutral() {
        stepPulseJob?.cancel()
        pressedDirections.clear()
        knobNormX = 0f
        knobNormY = 0f
        isPressed = false
        isRunDetent = false
        isShiftHeld = false
        currentOnStateChanged(TouchJoystickState.NEUTRAL)
    }

    fun triggerDiscreteStep(direction: JoystickDirection) {
        val externalStep = currentOnDiscreteStep
        if (externalStep != null) {
            performHaptic(HapticEffect.MOVEMENT_PRESS)
            externalStep(direction)
            return
        }
        stepPulseJob?.cancel()
        val (state, knob) = VirtualJoystickAccessibility.resolveKeysState(
            pressedDirections = setOf(direction),
            horizontalMode = currentHorizontalMode,
            shiftHeld = false,
        )
        knobNormX = knob.first
        knobNormY = knob.second
        isPressed = state.active
        isRunDetent = state.runDetent
        performHaptic(HapticEffect.MOVEMENT_PRESS)
        currentOnStateChanged(state)
        stepPulseJob = scope.launch {
            try {
                delay(VirtualJoystickAccessibility.DEFAULT_STEP_PULSE_MS)
            } finally {
                if (pressedDirections.isEmpty()) {
                    knobNormX = 0f
                    knobNormY = 0f
                    isPressed = false
                    isRunDetent = false
                    currentOnStateChanged(TouchJoystickState.NEUTRAL)
                }
            }
        }
    }

    val joystickCd = stringResource(
        if (horizontalMode == JoystickHorizontalMode.TURN) {
            R.string.world_touch_joystick_turn_cd
        } else {
            R.string.world_touch_joystick_strafe_cd
        },
    )
    val joystickStateDesc = stringResource(
        when {
            isRunDetent -> R.string.world_touch_joystick_state_running
            isPressed -> R.string.world_touch_joystick_state_active
            else -> R.string.world_touch_joystick_state_neutral
        },
    )
    val actionLabels = VirtualJoystickActionLabels(
        moveForward = stringResource(R.string.world_touch_joystick_action_forward),
        moveBackward = stringResource(R.string.world_touch_joystick_action_backward),
        turnLeft = stringResource(R.string.world_touch_joystick_action_turn_left),
        turnRight = stringResource(R.string.world_touch_joystick_action_turn_right),
        strafeLeft = stringResource(R.string.world_touch_joystick_action_strafe_left),
        strafeRight = stringResource(R.string.world_touch_joystick_action_strafe_right),
        switchToDpad = stringResource(R.string.world_touch_joystick_action_switch_dpad),
    )

    DisposableEffect(Unit) {
        onDispose { resetToNeutral() }
    }

    LaunchedEffect(windowInfo.isWindowFocused) {
        if (!windowInfo.isWindowFocused) {
            resetToNeutral()
        }
    }

    LaunchedEffect(horizontalMode) {
        when {
            pressedDirections.isNotEmpty() -> {
                val (state, knob) = VirtualJoystickAccessibility.resolveKeysState(
                    pressedDirections = pressedDirections,
                    horizontalMode = horizontalMode,
                    shiftHeld = isShiftHeld,
                )
                knobNormX = knob.first
                knobNormY = knob.second
                isPressed = state.active
                isRunDetent = state.runDetent
                currentOnStateChanged(state)
            }

            isPressed -> {
                val (state, _) = VirtualJoystickMath.resolve(
                    dxPx = knobNormX * currentMaxRadiusPx,
                    dyPx = -knobNormY * currentMaxRadiusPx,
                    maxRadiusPx = currentMaxRadiusPx,
                    horizontalMode = horizontalMode,
                )
                isRunDetent = state.runDetent
                currentOnStateChanged(state)
            }
        }
    }

    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .size(diameter)
            .onFocusChanged { focusState ->
                if (!focusState.isFocused && (pressedDirections.isNotEmpty() || isPressed)) {
                    resetToNeutral()
                }
            }
            .linkpointFocusable(shape = CircleShape)
            .onKeyEvent { event ->
                isShiftHeld = event.isShiftPressed
                VirtualJoystickAccessibility.handleJoystickKeyEvent(
                    key = event.key,
                    type = event.type,
                    isShiftPressed = event.isShiftPressed,
                    pressedDirections = pressedDirections,
                    horizontalMode = currentHorizontalMode,
                    onStateResolved = { state, knob ->
                        knobNormX = knob.first
                        knobNormY = knob.second
                        if (state.runDetent && !isRunDetent) {
                            performHaptic(HapticEffect.SELECTION_TICK)
                        } else if (state.active && !isPressed) {
                            performHaptic(HapticEffect.MOVEMENT_PRESS)
                        }
                        isPressed = state.active
                        isRunDetent = state.runDetent
                        currentOnStateChanged(state)
                    },
                )
            }
            .semantics(
                properties = VirtualJoystickAccessibility.buildJoystickSemantics(
                    contentDescription = joystickCd,
                    stateDescription = joystickStateDesc,
                    horizontalMode = horizontalMode,
                    labels = actionLabels,
                    onStepDirection = { dir -> triggerDiscreteStep(dir) },
                    onSwitchToDpad = currentOnSwitchToDpad?.let { callback ->
                        {
                            resetToNeutral()
                            callback()
                        }
                    },
                ),
            )
            .testTag("world_touch_joystick")
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    down.consume()
                    val center = Offset(size.width / 2f, size.height / 2f)
                    isPressed = true
                    performHaptic(HapticEffect.MOVEMENT_PRESS)

                    fun emitForPosition(pos: Offset) {
                        val (state, norm) = VirtualJoystickMath.resolve(
                            dxPx = pos.x - center.x,
                            dyPx = pos.y - center.y,
                            maxRadiusPx = currentMaxRadiusPx,
                            horizontalMode = currentHorizontalMode,
                        )
                        knobNormX = norm.first
                        knobNormY = norm.second
                        if (state.runDetent && !isRunDetent) {
                            performHaptic(HapticEffect.SELECTION_TICK)
                        }
                        isRunDetent = state.runDetent
                        currentOnStateChanged(state)
                    }

                    try {
                        emitForPosition(down.position)
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id }
                            if (change == null || !change.pressed) {
                                break
                            }
                            change.consume()
                            emitForPosition(change.position)
                        }
                    } finally {
                        knobNormX = 0f
                        knobNormY = 0f
                        isPressed = false
                        isRunDetent = false
                        currentOnStateChanged(TouchJoystickState.NEUTRAL)
                    }
                }
            },
    ) {
        Canvas(modifier = Modifier.size(diameter)) {
            val center = Offset(size.width / 2f, size.height / 2f)
            val outerRadius = size.minDimension * 0.46f
            val runRingRadius = VirtualJoystickMath.runRingRadiusPx(maxRadiusPx)
            val strokePx = layout.borderWidth.coerceAtLeast(1.dp).toPx()
            val colors = resolveJoystickContrastColors(
                colorScheme = cs,
                extra = lp,
                isPressed = isPressed,
                isRunDetent = isRunDetent,
            )

            // High-opacity themed base fill for strong separation over bright/dark 3D scenes
            drawCircle(
                color = colors.baseFill,
                radius = outerRadius,
                center = center,
            )
            // Dual-ring outer halo + border (matching WorldCenterReticle) for >= 3.0:1 over black & white scenes
            val outerStrokeWidth = if (isRunDetent) strokePx * 2.2f else strokePx * 1.6f
            drawCircle(
                color = colors.outerHalo,
                radius = outerRadius,
                center = center,
                style = Stroke(width = outerStrokeWidth + strokePx * 2.0f),
            )
            drawCircle(
                color = colors.outerBorder,
                radius = outerRadius,
                center = center,
                style = Stroke(width = outerStrokeWidth),
            )
            // Contrasting inner run-threshold guide ring with subtle halo
            drawCircle(
                color = colors.guideHalo,
                radius = runRingRadius,
                center = center,
                style = Stroke(width = strokePx * 2.4f),
            )
            drawCircle(
                color = colors.runGuideRing,
                radius = runRingRadius,
                center = center,
                style = Stroke(width = strokePx * 1.25f),
            )
            // Crosshair direction ticks with contrasting outer halo
            val tickInner = outerRadius * 0.72f
            val tickOuter = outerRadius * 0.88f
            val tickHaloWidth = strokePx * 3.0f
            val tickWidth = strokePx * 1.6f
            val tickSegments = arrayOf(
                Offset(center.x, center.y - tickInner) to Offset(center.x, center.y - tickOuter),
                Offset(center.x, center.y + tickInner) to Offset(center.x, center.y + tickOuter),
                Offset(center.x - tickInner, center.y) to Offset(center.x - tickOuter, center.y),
                Offset(center.x + tickInner, center.y) to Offset(center.x + tickOuter, center.y),
            )
            for ((start, end) in tickSegments) {
                drawLine(colors.tickHalo, start, end, strokeWidth = tickHaloWidth)
                drawLine(colors.directionTick, start, end, strokeWidth = tickWidth)
            }

            // Thumbstick knob
            val knobCenter = Offset(
                x = center.x + knobNormX * maxRadiusPx,
                y = center.y - knobNormY * maxRadiusPx,
            )
            val knobRadius = outerRadius * 0.40f
            drawCircle(
                color = when {
                    isRunDetent -> cs.tertiaryContainer
                    isPressed -> cs.primaryContainer
                    else -> cs.surfaceContainerHigh.copy(alpha = 0.94f)
                },
                radius = knobRadius,
                center = knobCenter,
            )
            drawCircle(
                color = when {
                    isRunDetent -> cs.tertiary
                    isPressed -> cs.primary
                    else -> cs.outline
                },
                radius = knobRadius,
                center = knobCenter,
                style = Stroke(width = strokePx * 1.8f),
            )
            drawCircle(
                color = when {
                    isRunDetent -> cs.tertiary
                    isPressed -> cs.primary
                    else -> cs.onSurfaceVariant.copy(alpha = 0.65f)
                },
                radius = knobRadius * 0.24f,
                center = knobCenter,
            )
        }
    }
}

internal const val JOYSTICK_BASE_FILL_IDLE_ALPHA: Float = 0.80f
internal const val JOYSTICK_BASE_FILL_PRESSED_ALPHA: Float = 0.88f
internal const val JOYSTICK_RUN_GUIDE_IDLE_ALPHA: Float = 1.0f
internal const val JOYSTICK_RUN_GUIDE_ACTIVE_ALPHA: Float = 1.0f
internal const val JOYSTICK_DIRECTION_TICK_ALPHA: Float = 1.0f

/** Resolved high-contrast colors for [VirtualTouchJoystick] rings, halos, and direction ticks. */
internal data class JoystickContrastColors(
    val baseFill: Color,
    val outerBorder: Color,
    val outerHalo: Color,
    val runGuideRing: Color,
    val guideHalo: Color,
    val directionTick: Color,
    val tickHalo: Color,
)

/**
 * Resolves [VirtualTouchJoystick] ring, halo, and tick colors so the dual-ring pattern
 * maintains >= 3.0:1 non-text contrast over both pure black and pure white 3D scenes.
 */
internal fun resolveJoystickContrastColors(
    colorScheme: ColorScheme,
    extra: LinkpointColors,
    isPressed: Boolean,
    isRunDetent: Boolean,
): JoystickContrastColors {
    val baseFill = colorScheme.surface.copy(
        alpha = if (isPressed) JOYSTICK_BASE_FILL_PRESSED_ALPHA else JOYSTICK_BASE_FILL_IDLE_ALPHA,
    )
    val outerBorder = when {
        isRunDetent -> colorScheme.tertiary
        isPressed -> colorScheme.primary
        else -> extra.trackOutline
    }
    val outerHalo = ColorContrast.bestOnColor(
        container = outerBorder,
        preferred = extra.reticleHalo,
        alternate = colorScheme.surface,
        minRatio = ColorContrast.WCAG_AA_CHROME,
    )
    val runGuideBase = if (isRunDetent) colorScheme.tertiary else extra.trackOutline
    val runGuideRing = runGuideBase.copy(
        alpha = if (isRunDetent) JOYSTICK_RUN_GUIDE_ACTIVE_ALPHA else JOYSTICK_RUN_GUIDE_IDLE_ALPHA,
    )
    val guideHalo = ColorContrast.bestOnColor(
        container = runGuideBase,
        preferred = extra.reticleHalo,
        alternate = colorScheme.surface,
        minRatio = ColorContrast.WCAG_AA_CHROME,
    )
    val directionTick = colorScheme.onSurface.copy(alpha = JOYSTICK_DIRECTION_TICK_ALPHA)
    val tickHalo = ColorContrast.bestOnColor(
        container = colorScheme.onSurface,
        preferred = extra.reticleHalo,
        alternate = colorScheme.surface,
        minRatio = ColorContrast.WCAG_AA_CHROME,
    )
    return JoystickContrastColors(
        baseFill = baseFill,
        outerBorder = outerBorder,
        outerHalo = outerHalo,
        runGuideRing = runGuideRing,
        guideHalo = guideHalo,
        directionTick = directionTick,
        tickHalo = tickHalo,
    )
}
