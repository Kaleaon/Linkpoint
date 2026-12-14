package app.linkpoint.viewer.ui

import android.view.SurfaceView
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.linkpoint.core.diagnostics.BugReportSeverity
import app.linkpoint.core.worlds.MoveInput
import app.linkpoint.core.worlds.WorldSession
import app.linkpoint.viewer.R
import app.linkpoint.viewer.ViewerHost
import app.linkpoint.viewer.input.InputAxesState
import app.linkpoint.viewer.input.InputConfig
import app.linkpoint.viewer.input.WorldAction
import app.linkpoint.viewer.ui.components.ConfirmDestructiveDialog
import app.linkpoint.viewer.ui.components.ThemedButton
import app.linkpoint.viewer.ui.components.ThemedButtonVariant
import app.linkpoint.viewer.ui.components.ThemedHoldActionButton
import app.linkpoint.viewer.world.FilamentRuntimeState
import app.linkpoint.viewer.world.PlanetRenderer
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicReference

internal const val PLANET_TOUCH_TURN_RATE_RAD_PER_SEC = 1.8
internal const val PLANET_TOUCH_PITCH_RATE_RAD_PER_SEC = 1.2
internal const val PLANET_LOOK_YAW_RATE_RAD_PER_SEC = 2.2
internal const val PLANET_LOOK_PITCH_RATE_RAD_PER_SEC = 1.8

/**
 * Thread-safe merger for [PlanetScreen] touch [HoldPad] state, one-shot jump latch,
 * and hardware [InputAxesState] from `host.worldInput`.
 */
internal class PlanetInputController(
    val inputRef: AtomicReference<MoveInput> = AtomicReference(MoveInput.NONE),
) {
    private val lock = Any()
    private var turnLeftHeld = false
    private var turnRightHeld = false
    private var lookUpHeld = false
    private var lookDownHeld = false
    private var strafeLeftHeld = false
    private var strafeRightHeld = false
    private var forwardHeld = false
    private var backwardHeld = false
    private var ascendHeld = false
    private var descendHeld = false
    private var pendingJump = false
    private var flyEnabled = false
    private var hardwareAxes = InputAxesState()
    private var inputConfig = InputConfig.DEFAULT

    fun setTurnLeft(held: Boolean) = updateLocked { turnLeftHeld = held }
    fun setTurnRight(held: Boolean) = updateLocked { turnRightHeld = held }
    fun setLookUp(held: Boolean) = updateLocked { lookUpHeld = held }
    fun setLookDown(held: Boolean) = updateLocked { lookDownHeld = held }
    fun setStrafeLeft(held: Boolean) = updateLocked { strafeLeftHeld = held }
    fun setStrafeRight(held: Boolean) = updateLocked { strafeRightHeld = held }
    fun setForward(held: Boolean) = updateLocked { forwardHeld = held }
    fun setBackward(held: Boolean) = updateLocked { backwardHeld = held }
    fun setAscend(held: Boolean) = updateLocked { ascendHeld = held }
    fun setDescend(held: Boolean) = updateLocked { descendHeld = held }

    fun setFly(enabled: Boolean) = updateLocked {
        flyEnabled = enabled
        if (!enabled) {
            ascendHeld = false
            descendHeld = false
        }
    }

    /** Latch a single-tick jump impulse consumed by [consumeForTick] without spawning threads. */
    fun triggerJump() = updateLocked {
        pendingJump = true
    }

    fun updateHardwareInput(axes: InputAxesState, config: InputConfig) = updateLocked {
        hardwareAxes = axes
        inputConfig = config
    }

    /** Clears all held touch/hardware movement and pending jump on lifecycle pause or dispose. */
    fun resetForPause() {
        synchronized(lock) {
            turnLeftHeld = false
            turnRightHeld = false
            lookUpHeld = false
            lookDownHeld = false
            strafeLeftHeld = false
            strafeRightHeld = false
            forwardHeld = false
            backwardHeld = false
            ascendHeld = false
            descendHeld = false
            pendingJump = false
            hardwareAxes = InputAxesState()
            inputRef.set(MoveInput.NONE)
        }
    }

    /** Restores merged state (such as active fly toggle) when the screen resumes. */
    fun syncOnResume(axes: InputAxesState, config: InputConfig) = updateLocked {
        hardwareAxes = axes
        inputConfig = config
    }

    /**
     * Reads the merged [MoveInput] for the current renderer frame and atomically consumes
     * any latched one-shot jump impulse so it fires for a single simulation tick.
     */
    fun consumeForTick(): MoveInput = synchronized(lock) {
        val merged = buildMergedInputLocked(includeJumpLatch = true)
        if (pendingJump) {
            pendingJump = false
            inputRef.set(buildMergedInputLocked(includeJumpLatch = false))
        } else {
            inputRef.set(merged)
        }
        merged
    }

    private fun updateLocked(block: () -> Unit) {
        synchronized(lock) {
            block()
            inputRef.set(buildMergedInputLocked(includeJumpLatch = true))
        }
    }

    private fun buildMergedInputLocked(includeJumpLatch: Boolean): MoveInput {
        val touchForward = (if (forwardHeld) 1.0 else 0.0) - (if (backwardHeld) 1.0 else 0.0)
        val touchStrafe = (if (strafeRightHeld) 1.0 else 0.0) - (if (strafeLeftHeld) 1.0 else 0.0)
        val touchYawRate =
            ((if (turnLeftHeld) 1.0 else 0.0) - (if (turnRightHeld) 1.0 else 0.0)) * PLANET_TOUCH_TURN_RATE_RAD_PER_SEC
        val touchPitchRate =
            ((if (lookUpHeld) 1.0 else 0.0) - (if (lookDownHeld) 1.0 else 0.0)) * PLANET_TOUCH_PITCH_RATE_RAD_PER_SEC

        // WorldInput.moveStrafe uses +1 = left, -1 = right; MoveInput.strafe uses +1 = right.
        val forward = (touchForward + hardwareAxes.moveForward.toDouble()).coerceIn(-1.0, 1.0)
        val strafe = (touchStrafe - hardwareAxes.moveStrafe.toDouble()).coerceIn(-1.0, 1.0)
        val yawRate = touchYawRate +
            hardwareAxes.turnYaw.toDouble() * inputConfig.turnSpeedRadPerSec.toDouble() -
            hardwareAxes.lookYaw.toDouble() * PLANET_LOOK_YAW_RATE_RAD_PER_SEC
        val pitchRate = touchPitchRate +
            hardwareAxes.lookPitch.toDouble() * PLANET_LOOK_PITCH_RATE_RAD_PER_SEC
        val jump = (includeJumpLatch && pendingJump) || ascendHeld || hardwareAxes.moveUp > 0.5f
        val descend = descendHeld || hardwareAxes.moveUp < -0.5f

        return MoveInput(
            strafe = strafe,
            forward = forward,
            yawRate = yawRate,
            pitchRate = pitchRate,
            jump = jump,
            descend = descend,
            fly = flyEnabled,
        )
    }
}

/**
 * B0 manifold planet screen. Controls are plain hold/tap pads (no
 * long-press or gesture-only input — Joe's phone has neither to spare).
 * Movement intent is merged from touch pads and `host.worldInput` into an
 * [AtomicReference] the renderer reads each frame; the session itself is
 * f64 world space (see WorldSession).
 */
@Composable
fun PlanetScreen(host: ViewerHost, session: WorldSession) {
    val inputController = remember { PlanetInputController() }
    val lifecycleOwner = LocalLifecycleOwner.current
    var fly by remember { mutableStateOf(false) }
    var hudControlFocused by remember { mutableStateOf(false) }
    var readout by remember { mutableStateOf("") }
    var showLeaveConfirm by remember(session) { mutableStateOf(false) }
    var rendererErrorDetail by remember {
        mutableStateOf(
            FilamentRuntimeState.initError?.let { err ->
                err.message?.trim()?.takeIf { it.isNotEmpty() }?.take(120) ?: err::class.java.simpleName
            },
        )
    }

    val latestShowLeaveConfirm by rememberUpdatedState(showLeaveConfirm)

    fun requestLeaveConfirm() {
        host.worldInput.clearHeld()
        inputController.resetForPause()
        showLeaveConfirm = true
    }

    BackHandler(enabled = !showLeaveConfirm) {
        requestLeaveConfirm()
    }

    LaunchedEffect(hudControlFocused) {
        host.worldInput.viewportFocused = !hudControlFocused
    }

    LaunchedEffect(showLeaveConfirm) {
        host.worldInput.overlayOpen = showLeaveConfirm
        if (showLeaveConfirm) {
            host.worldInput.clearHeld()
            inputController.resetForPause()
        } else {
            inputController.syncOnResume(host.worldInput.axes.value, host.worldInput.config.value)
        }
    }

    DisposableEffect(lifecycleOwner, host.worldInput, inputController) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> {
                    host.worldInput.overlayOpen = latestShowLeaveConfirm
                    host.worldInput.viewportFocused = !hudControlFocused
                    host.worldInput.worldActive = true
                    if (!latestShowLeaveConfirm) {
                        inputController.syncOnResume(host.worldInput.axes.value, host.worldInput.config.value)
                    }
                }

                Lifecycle.Event.ON_PAUSE -> {
                    host.worldInput.worldActive = false
                    host.worldInput.clearHeld()
                    inputController.resetForPause()
                }

                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        if (lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
            host.worldInput.overlayOpen = latestShowLeaveConfirm
            host.worldInput.viewportFocused = !hudControlFocused
            host.worldInput.worldActive = true
            if (!latestShowLeaveConfirm) {
                inputController.syncOnResume(host.worldInput.axes.value, host.worldInput.config.value)
            }
        }
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            host.worldInput.overlayOpen = false
            host.worldInput.worldActive = false
            host.worldInput.viewportFocused = true
            host.worldInput.clearHeld()
            inputController.resetForPause()
        }
    }

    LaunchedEffect(host.worldInput, inputController) {
        combine(host.worldInput.axes, host.worldInput.config) { axes, config -> axes to config }
            .collect { (axes, config) ->
                inputController.updateHardwareInput(axes, config)
            }
    }

    LaunchedEffect(host.worldInput, inputController) {
        host.worldInput.actions.collect { action ->
            if (action == WorldAction.TOGGLE_FLY) {
                val nextFly = !fly
                fly = nextFly
                inputController.setFly(nextFly)
            }
        }
    }

    LaunchedEffect(host.worldInput, inputController) {
        host.worldInput.movementPulses.collect { action ->
            if (action == WorldAction.JUMP_FLY_UP && !fly) {
                inputController.triggerJump()
            }
        }
    }

    LaunchedEffect(session) {
        while (true) {
            val st = session.state
            readout = "%.1f, %.1f, %.1f m · %s".format(
                st.position.x,
                st.position.y,
                st.position.z,
                if (st.grounded) "grounded" else "airborne",
            )
            delay(250)
        }
    }

    Box(Modifier.fillMaxSize()) {
        val initErrorDetail = rendererErrorDetail
        if (initErrorDetail != null) {
            Surface(
                shape = MaterialTheme.shapes.medium,
                tonalElevation = 2.dp,
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(horizontal = 24.dp)
                    .testTag("planet_renderer_unavailable"),
            ) {
                Text(
                    text = stringResource(R.string.render_fallback_filament_init_failed, initErrorDetail),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(16.dp),
                )
            }
        } else {
            AndroidView(
                factory = { ctx ->
                    SurfaceView(ctx).also { sv ->
                        try {
                            val renderer = PlanetRenderer(ctx, session) { inputController.consumeForTick() }
                            sv.holder.addCallback(renderer)
                            sv.tag = renderer
                        } catch (t: Throwable) {
                            val _ = host.bugReporter.captureException(
                                throwable = t,
                                severity = BugReportSeverity.RENDERER_ERROR,
                                title = "PlanetRenderer init failed",
                            )
                            rendererErrorDetail = t.message?.trim()?.takeIf { it.isNotEmpty() }?.take(120)
                                ?: t::class.java.simpleName
                        }
                    }
                },
                onRelease = { sv ->
                    val renderer = sv.tag as? PlanetRenderer
                    if (renderer != null) {
                        sv.holder.removeCallback(renderer)
                        sv.tag = null
                        renderer.destroy()
                    }
                },
                modifier = Modifier.fillMaxSize().testTag("planet_surface"),
            )
        }

        Column(
            Modifier
                .fillMaxSize()
                .systemBarsPadding()
                .padding(12.dp)
                .onFocusChanged { hudControlFocused = it.hasFocus },
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            Surface(shape = MaterialTheme.shapes.medium, tonalElevation = 3.dp) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column {
                        Text(session.params.name, style = MaterialTheme.typography.titleMedium)
                        Text(
                            "${session.displayName} · seed ${session.params.seed} · $readout",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    ThemedButton(
                        onClick = { requestLeaveConfirm() },
                        variant = ThemedButtonVariant.OUTLINED,
                        modifier = Modifier.testTag("planet_leave"),
                    ) { Text(stringResource(R.string.world_planet_leave)) }
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    // Left cluster: turn + strafe
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        HoldPad("⟲", "Turn left", "planet_turn_left") { held ->
                            inputController.setTurnLeft(held)
                        }
                        HoldPad("⟳", "Turn right", "planet_turn_right") { held ->
                            inputController.setTurnRight(held)
                        }
                    }
                    // Right cluster: look + jump/fly
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        HoldPad("Look ↑", "Look up", "planet_look_up") { held ->
                            inputController.setLookUp(held)
                        }
                        HoldPad("Look ↓", "Look down", "planet_look_down") { held ->
                            inputController.setLookDown(held)
                        }
                    }
                }
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.Bottom,
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        HoldPad("◀", "Strafe left", "planet_strafe_left") { held ->
                            inputController.setStrafeLeft(held)
                        }
                        HoldPad("▶", "Strafe right", "planet_strafe_right") { held ->
                            inputController.setStrafeRight(held)
                        }
                    }
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            val jumpLabel = stringResource(if (fly) R.string.world_world_up else R.string.world_world_jump)
                            if (fly) {
                                HoldPad(jumpLabel, jumpLabel, "planet_jump") { held ->
                                    inputController.setAscend(held)
                                }
                            } else {
                                ThemedButton(
                                    onClick = { inputController.triggerJump() },
                                    modifier = Modifier.size(width = 76.dp, height = 56.dp).testTag("planet_jump"),
                                ) { Text(jumpLabel) }
                            }
                            if (fly) {
                                val descendLabel = stringResource(R.string.world_world_down)
                                HoldPad(descendLabel, descendLabel, "planet_descend") { held ->
                                    inputController.setDescend(held)
                                }
                            }
                        }
                        ThemedButton(
                            onClick = {
                                val nextFly = !fly
                                fly = nextFly
                                inputController.setFly(nextFly)
                            },
                            variant = ThemedButtonVariant.OUTLINED,
                            modifier = Modifier.size(width = 76.dp, height = 56.dp).testTag("planet_fly"),
                        ) { Text(if (fly) "Fly ✓" else "Fly") }
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        HoldPad("▲", "Move forward", "planet_forward") { held ->
                            inputController.setForward(held)
                        }
                        HoldPad("▼", "Move backward", "planet_back") { held ->
                            inputController.setBackward(held)
                        }
                    }
                }
                Spacer(Modifier.size(4.dp))
            }
        }
    }

    if (showLeaveConfirm) {
        ConfirmDestructiveDialog(
            title = stringResource(R.string.world_planet_leave_confirm_title),
            message = stringResource(R.string.world_planet_leave_confirm_message, session.params.name),
            confirmLabel = stringResource(R.string.world_planet_leave),
            onConfirm = {
                showLeaveConfirm = false
                host.leaveWorld()
            },
            onDismiss = { showLeaveConfirm = false },
            confirmTestTag = "planet_leave_confirm",
            dismissTestTag = "planet_leave_dismiss",
        )
    }
}

private const val HOLD_PAD_TAP_PULSE_MS = 180L

/** Press-and-hold pad: reports held state; plain tap and assistive activation also work (brief hold). */
@Composable
private fun HoldPad(
    label: String,
    contentDescription: String,
    tag: String,
    onHeld: (Boolean) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var held by remember { mutableStateOf(false) }
    var tapPulseJob by remember { mutableStateOf<Job?>(null) }
    val latestOnHeld by rememberUpdatedState(onHeld)

    ThemedHoldActionButton(
        active = held,
        onHoldStart = {
            tapPulseJob?.cancel()
            held = true
            latestOnHeld(true)
        },
        onHoldEnd = {
            tapPulseJob?.cancel()
            held = false
            latestOnHeld(false)
        },
        onAccessibleActivate = {
            tapPulseJob?.cancel()
            held = true
            latestOnHeld(true)
            tapPulseJob =
                scope.launch {
                    try {
                        delay(HOLD_PAD_TAP_PULSE_MS)
                    } finally {
                        held = false
                        latestOnHeld(false)
                    }
                }
        },
        contentDescription = contentDescription,
        stateDescription = if (held) "Held" else "Released",
        shape = MaterialTheme.shapes.medium,
        tonalElevation = 4.dp,
        pointerInputKey = tag,
        modifier = Modifier.size(width = 64.dp, height = 56.dp).testTag(tag),
    ) {
        Text(label, style = MaterialTheme.typography.titleMedium)
    }
}
