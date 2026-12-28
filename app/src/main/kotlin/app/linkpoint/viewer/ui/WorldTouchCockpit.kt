package app.linkpoint.viewer.ui

import android.os.SystemClock
import androidx.annotation.StringRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.automirrored.filled.DirectionsRun
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.RotateRight
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.CastConnected
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ControlCamera
import androidx.compose.material.icons.filled.EventSeat
import androidx.compose.material.icons.filled.Gamepad
import androidx.compose.material.icons.filled.Inventory2
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.KeyboardDoubleArrowLeft
import androidx.compose.material.icons.filled.KeyboardDoubleArrowRight
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Radar
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material.icons.filled.TouchApp
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import app.linkpoint.core.model.ScriptControlState
import app.linkpoint.core.scene.CameraMode
import app.linkpoint.core.scene.CameraRig
import app.linkpoint.core.scene.CameraSnapPreset
import app.linkpoint.viewer.R
import app.linkpoint.viewer.ViewerHost
import app.linkpoint.viewer.data.JoystickHorizontalMode
import app.linkpoint.viewer.data.MovementControlStyle
import app.linkpoint.viewer.input.WorldAction
import app.linkpoint.viewer.theme.LocalLinkpointLayout
import app.linkpoint.viewer.theme.LocalLinkpointLook
import app.linkpoint.viewer.ui.components.ThemedButton
import app.linkpoint.viewer.ui.components.ThemedButtonVariant
import app.linkpoint.viewer.ui.components.ThemedChip
import app.linkpoint.viewer.ui.components.ThemedFilledTonalIconButton
import app.linkpoint.viewer.ui.components.ThemedFlowActionRow
import app.linkpoint.viewer.ui.components.ThemedSurface
import app.linkpoint.viewer.ui.components.ThemedSurfaceRole
import app.linkpoint.viewer.ui.components.ThemedSwitch
import app.linkpoint.viewer.ui.components.UiInteractionSound
import app.linkpoint.viewer.ui.components.audioClickable
import app.linkpoint.viewer.ui.components.audioToggleable
import app.linkpoint.viewer.ui.components.linkpointFocusable
import app.linkpoint.viewer.world.ExternalPresentationState
import kotlin.math.abs

/** Dedicated full-screen tools available on the primary display during Theater Mode. */
enum class TouchCockpitTab(
    @param:StringRes val labelRes: Int,
    val icon: ImageVector,
) {
    TRACKPAD(R.string.world_touch_cockpit_tab_trackpad, Icons.Filled.TouchApp),
    CHAT(R.string.world_touch_cockpit_tab_chat, Icons.AutoMirrored.Filled.Chat),
    RADAR(R.string.world_touch_cockpit_tab_radar, Icons.Filled.Radar),
    INVENTORY(R.string.world_touch_cockpit_tab_inventory, Icons.Filled.Inventory2),
    PHOTOTOOLS(R.string.world_touch_cockpit_tab_phototools, Icons.Filled.CameraAlt),
}

/** Avatar locomotion, posture, and permission state rendered inside [WorldTouchCockpit]. */
data class TouchCockpitDriveState(
    val isConnected: Boolean = true,
    val isSeated: Boolean = false,
    val isGroundSitting: Boolean = false,
    val isFlying: Boolean = false,
    val alwaysRun: Boolean = false,
    val camMode: CameraMode = CameraMode.ORBIT,
    val movementControlStyle: MovementControlStyle = MovementControlStyle.JOYSTICK,
    val joystickHorizontalMode: JoystickHorizontalMode = JoystickHorizontalMode.TURN,
    val parcelAllowsFly: Boolean = true,
    val rlvaCanFly: Boolean = true,
    val rlvaCanAlwaysRun: Boolean = true,
    val rlvaCanSitGround: Boolean = true,
    val rlvaCanUnsit: Boolean = true,
    val scriptControls: ScriptControlState = ScriptControlState(),
)

/** Callbacks for touch locomotion and posture actions inside [WorldTouchCockpit]. */
data class TouchCockpitDriveCallbacks(
    val onTouchJoystickStateChange: (TouchJoystickState) -> Unit = {},
    val onPulseForwardStep: (Int) -> Unit = {},
    val onPulseTurnStep: (Int) -> Unit = {},
    val onPulseStrafeStep: (Int) -> Unit = {},
    val onPulseVerticalStep: (Int) -> Unit = {},
    val onCancelVerticalStep: () -> Unit = {},
    val onToggleFly: () -> Unit = {},
    val onToggleAlwaysRun: () -> Unit = {},
    val onSitOnGround: () -> Unit = {},
    val onStandUp: () -> Unit = {},
    val onToggleMovementStyle: () -> Unit = {},
    val onToggleHorizontalMode: () -> Unit = {},
)

/** Shared press interaction sources so sustained holds on cockpit buttons drive continuous movement. */
class TouchCockpitDriveInteractions(
    val forward: MutableInteractionSource = MutableInteractionSource(),
    val back: MutableInteractionSource = MutableInteractionSource(),
    val left: MutableInteractionSource = MutableInteractionSource(),
    val right: MutableInteractionSource = MutableInteractionSource(),
    val up: MutableInteractionSource = MutableInteractionSource(),
    val down: MutableInteractionSource = MutableInteractionSource(),
)

internal fun isTheaterFlyEnabled(
    isConnected: Boolean,
    isFlying: Boolean,
    rlvaCanFly: Boolean,
    parcelAllowsFly: Boolean,
): Boolean = isConnected && (isFlying || (rlvaCanFly && parcelAllowsFly))

internal const val TRACKPAD_PINCH_ZOOM_SENSITIVITY_METERS = 4.5f
internal const val TRACKPAD_ZOOM_STEP_METERS = 1.0f
internal const val TRACKPAD_KEY_ORBIT_STEP_PX = 24f

/**
 * Primary-screen Touch Cockpit displayed while Linkpoint projects a full-screen 3D world onto an
 * external `android.app.Presentation` display. Provides an integrated avatar drive deck and
 * multi-touch camera trackpad, a persistent Stand bar whenever seated, a quick toggle for HUD-free
 * vs HUD-visible external projection, and full-screen Chat, Radar, Inventory, and Phototools panes.
 */
@Composable
fun WorldTouchCockpit(
    presentationState: ExternalPresentationState,
    cameraRig: CameraRig,
    bodyYawRadians: Float,
    onToggleShowWornHuds: (Boolean) -> Unit,
    onExitTheaterMode: () -> Unit,
    chatContent: @Composable () -> Unit,
    radarContent: @Composable () -> Unit,
    inventoryContent: @Composable () -> Unit,
    phototoolsContent: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    onSelectRadarTab: () -> Unit = {},
    selectedTab: TouchCockpitTab? = null,
    onSelectTab: ((TouchCockpitTab) -> Unit)? = null,
    worldKeyboardFocusActive: Boolean = false,
    driveState: TouchCockpitDriveState = TouchCockpitDriveState(),
    driveCallbacks: TouchCockpitDriveCallbacks = TouchCockpitDriveCallbacks(),
    driveInteractions: TouchCockpitDriveInteractions? = null,
) {
    val cs = MaterialTheme.colorScheme
    var internalSelectedTab by rememberSaveable { mutableStateOf(TouchCockpitTab.TRACKPAD) }
    val activeTab = selectedTab ?: internalSelectedTab
    val selectTab: (TouchCockpitTab) -> Unit = { nextTab ->
        internalSelectedTab = nextTab
        onSelectTab?.invoke(nextTab)
    }
    val resolvedInteractions = driveInteractions ?: remember { TouchCockpitDriveInteractions() }

    LaunchedEffect(activeTab) {
        if (activeTab == TouchCockpitTab.RADAR) {
            onSelectRadarTab()
        }
    }

    Surface(
        modifier = modifier
            .fillMaxSize()
            .testTag("world_touch_cockpit"),
        color = cs.background,
        contentColor = cs.onBackground,
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            TouchCockpitHeader(
                presentationState = presentationState,
                onToggleShowWornHuds = onToggleShowWornHuds,
                onExitTheaterMode = onExitTheaterMode,
            )
            HorizontalDivider(color = cs.outlineVariant)
            TouchCockpitTabStrip(
                selectedTab = activeTab,
                onSelectTab = selectTab,
            )
            HorizontalDivider(color = cs.outlineVariant)
            if (driveState.isSeated) {
                TouchCockpitSeatedStandBanner(
                    isConnected = driveState.isConnected,
                    rlvaCanUnsit = driveState.rlvaCanUnsit,
                    onStandUp = driveCallbacks.onStandUp,
                )
                HorizontalDivider(color = cs.outlineVariant)
            }
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .testTag("world_touch_cockpit_content"),
            ) {
                when (activeTab) {
                    TouchCockpitTab.TRACKPAD -> CameraTrackpadPane(
                        cameraRig = cameraRig,
                        bodyYawRadians = bodyYawRadians,
                        showWornHuds = presentationState.showWornHudsOnExternalDisplay,
                        worldKeyboardFocusActive = worldKeyboardFocusActive,
                        driveState = driveState,
                        driveCallbacks = driveCallbacks,
                        driveInteractions = resolvedInteractions,
                        modifier = Modifier.fillMaxSize(),
                    )

                    TouchCockpitTab.CHAT -> Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .testTag("world_touch_cockpit_chat_pane"),
                    ) {
                        chatContent()
                    }

                    TouchCockpitTab.RADAR -> Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .testTag("world_touch_cockpit_radar_pane"),
                    ) {
                        radarContent()
                    }

                    TouchCockpitTab.INVENTORY -> Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .testTag("world_touch_cockpit_inventory_pane"),
                    ) {
                        inventoryContent()
                    }

                    TouchCockpitTab.PHOTOTOOLS -> Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = 8.dp, vertical = 6.dp)
                            .testTag("world_touch_cockpit_phototools_pane"),
                    ) {
                        phototoolsContent()
                    }
                }
            }
        }
    }
}

@Composable
fun WorldTouchCockpit(
    host: ViewerHost,
    presentationState: ExternalPresentationState,
    cameraRig: CameraRig,
    phototoolsContent: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    selectedTab: TouchCockpitTab? = null,
    onSelectTab: ((TouchCockpitTab) -> Unit)? = null,
    worldKeyboardFocusActive: Boolean = false,
    driveState: TouchCockpitDriveState = TouchCockpitDriveState(),
    driveCallbacks: TouchCockpitDriveCallbacks = TouchCockpitDriveCallbacks(),
    driveInteractions: TouchCockpitDriveInteractions? = null,
) {
    WorldTouchCockpit(
        presentationState = presentationState,
        cameraRig = cameraRig,
        bodyYawRadians = host.session.bodyYawRadians,
        onToggleShowWornHuds = host::setExternalDisplayShowWornHuds,
        onExitTheaterMode = { host.setTheaterModeEnabled(false) },
        chatContent = { ChatScreen(host) },
        radarContent = { PeopleHubScreen(host) },
        inventoryContent = { InventoryScreen(host) },
        phototoolsContent = phototoolsContent,
        onSelectRadarTab = { host.peopleHubTab.value = PeopleHubTab.NEARBY },
        selectedTab = selectedTab,
        onSelectTab = onSelectTab,
        worldKeyboardFocusActive = worldKeyboardFocusActive,
        driveState = driveState,
        driveCallbacks = driveCallbacks,
        driveInteractions = driveInteractions,
        modifier = modifier,
    )
}

@Composable
private fun TouchCockpitSeatedStandBanner(
    isConnected: Boolean,
    rlvaCanUnsit: Boolean,
    onStandUp: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val look = LocalLinkpointLook.current
    val standLockedState = stringResource(R.string.world_rlva_locked_state)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(look.panelSurface)
            .padding(horizontal = 12.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ThemedButton(
            enabled = isStandUpButtonEnabled(
                isConnected = isConnected,
                rlvaCanUnsit = rlvaCanUnsit,
            ),
            onClick = onStandUp,
            colors = ButtonDefaults.filledTonalButtonColors(
                containerColor = cs.tertiaryContainer,
                contentColor = cs.onTertiaryContainer,
            ),
            border = BorderStroke(look.controlBorderWidth, cs.tertiary.copy(alpha = 0.7f)),
            shape = look.chipShape,
            variant = ThemedButtonVariant.TONAL,
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minWidth = 128.dp, minHeight = 48.dp)
                .semantics {
                    if (!rlvaCanUnsit) {
                        stateDescription = standLockedState
                    }
                }
                .testTag("world_touch_cockpit_stand_button"),
        ) {
            Icon(
                imageVector = Icons.Filled.EventSeat,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
            )
            Spacer(Modifier.size(8.dp))
            Text(
                text = stringResource(R.string.world_world_action_stand),
                style = MaterialTheme.typography.titleSmall,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun TouchCockpitHeader(
    presentationState: ExternalPresentationState,
    onToggleShowWornHuds: (Boolean) -> Unit,
    onExitTheaterMode: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val look = LocalLinkpointLook.current
    val displayFallback = stringResource(R.string.world_touch_cockpit_external_display_fallback)
    val displayName = presentationState.activeDisplayName?.takeIf { it.isNotBlank() } ?: displayFallback
    val resolution = presentationState.activeResolutionLabel
    val displaySubtitle = if (resolution.isNotEmpty()) "$displayName • $resolution" else displayName
    val hudToggleCd = stringResource(R.string.world_touch_cockpit_show_hud_cd)
    val exitCd = stringResource(R.string.world_touch_cockpit_exit_cd)

    val density = look.densityTokens
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(look.panelSurface)
            .padding(horizontal = density.cardPadding, vertical = density.rowVerticalPadding),
        verticalArrangement = Arrangement.spacedBy(density.listSpacing),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(density.listSpacing),
        ) {
            Icon(
                imageVector = Icons.Filled.CastConnected,
                contentDescription = null,
                tint = cs.primary,
                modifier = Modifier.size(20.dp),
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.world_touch_cockpit_title),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = cs.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.semantics { heading() },
                )
                Text(
                    text = displaySubtitle,
                    style = MaterialTheme.typography.labelMedium,
                    color = cs.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.testTag("world_touch_cockpit_display_info"),
                )
            }
            ThemedButton(
                onClick = onExitTheaterMode,
                variant = ThemedButtonVariant.OUTLINED,
                shape = look.chipShape,
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .semantics { contentDescription = exitCd }
                    .testTag("world_touch_cockpit_exit_button"),
            ) {
                Icon(
                    imageVector = Icons.Filled.Close,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(Modifier.size(6.dp))
                Text(
                    text = stringResource(R.string.world_touch_cockpit_exit),
                    maxLines = 1,
                )
            }
        }
        ThemedSurface(
            role = ThemedSurfaceRole.TILE,
            shape = look.chipShape,
            containerColor = cs.surfaceContainerHigh,
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = 48.dp)
                .clip(look.chipShape)
                .audioToggleable(
                    value = presentationState.showWornHudsOnExternalDisplay,
                    role = Role.Switch,
                    onValueChange = onToggleShowWornHuds,
                )
                .semantics { contentDescription = hudToggleCd }
                .testTag("world_touch_cockpit_hud_toggle"),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.world_touch_cockpit_show_hud),
                        style = MaterialTheme.typography.labelLarge,
                        color = cs.onSurface,
                    )
                    Text(
                        text = stringResource(
                            if (presentationState.showWornHudsOnExternalDisplay) {
                                R.string.world_touch_cockpit_hud_visible_badge
                            } else {
                                R.string.world_touch_cockpit_hud_free_badge
                            },
                        ),
                        style = MaterialTheme.typography.labelMedium,
                        color = cs.onSurfaceVariant,
                    )
                }
                ThemedSwitch(
                    checked = presentationState.showWornHudsOnExternalDisplay,
                    onCheckedChange = null,
                )
            }
        }
    }
}

@Composable
private fun TouchCockpitTabStrip(
    selectedTab: TouchCockpitTab,
    onSelectTab: (TouchCockpitTab) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val look = LocalLinkpointLook.current
    ThemedFlowActionRow(
        modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
        horizontalSpacing = 6.dp,
        verticalSpacing = 6.dp,
    ) {
        for (tab in TouchCockpitTab.entries) {
            val selected = tab == selectedTab
            val label = stringResource(tab.labelRes)
            Surface(
                shape = look.chipShape,
                color = if (selected) cs.primaryContainer else cs.surfaceContainer,
                contentColor = if (selected) cs.onPrimaryContainer else cs.onSurface,
                border = BorderStroke(
                    width = look.controlBorderWidth.coerceAtLeast(1.dp),
                    color = if (selected) cs.primary else look.controlBorder,
                ),
                modifier = Modifier
                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                    .clip(look.chipShape)
                    .audioClickable(
                        role = Role.Tab,
                        sound = if (selected) null else UiInteractionSound.TAB_SWITCH,
                        onClick = { onSelectTab(tab) },
                    )
                    .testTag("world_touch_cockpit_tab_${tab.name.lowercase()}"),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(
                        imageVector = tab.icon,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        text = label,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

@Composable
private fun CameraTrackpadPane(
    cameraRig: CameraRig,
    bodyYawRadians: Float,
    showWornHuds: Boolean,
    worldKeyboardFocusActive: Boolean,
    driveState: TouchCockpitDriveState,
    driveCallbacks: TouchCockpitDriveCallbacks,
    driveInteractions: TouchCockpitDriveInteractions,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    val look = LocalLinkpointLook.current
    val layout = LocalLinkpointLayout.current
    val trackpadCd = stringResource(R.string.world_touch_cockpit_trackpad_cd)
    val orbitLeftLabel = stringResource(R.string.world_touch_cockpit_orbit_left)
    val orbitRightLabel = stringResource(R.string.world_touch_cockpit_orbit_right)
    val orbitUpLabel = stringResource(R.string.world_touch_cockpit_orbit_up)
    val orbitDownLabel = stringResource(R.string.world_touch_cockpit_orbit_down)
    val zoomInLabel = stringResource(R.string.world_touch_cockpit_zoom_in)
    val zoomOutLabel = stringResource(R.string.world_touch_cockpit_zoom_out)
    val resetCameraLabel = stringResource(R.string.world_touch_cockpit_preset_reset)

    val orbitLeft = { cameraRig.handleTouchDrag(deltaXPx = -TRACKPAD_KEY_ORBIT_STEP_PX, deltaYPx = 0f) }
    val orbitRight = { cameraRig.handleTouchDrag(deltaXPx = TRACKPAD_KEY_ORBIT_STEP_PX, deltaYPx = 0f) }
    val orbitUp = { cameraRig.handleTouchDrag(deltaXPx = 0f, deltaYPx = -TRACKPAD_KEY_ORBIT_STEP_PX) }
    val orbitDown = { cameraRig.handleTouchDrag(deltaXPx = 0f, deltaYPx = TRACKPAD_KEY_ORBIT_STEP_PX) }
    val zoomIn = { cameraRig.zoom(-TRACKPAD_ZOOM_STEP_METERS) }
    val zoomOut = { cameraRig.zoom(TRACKPAD_ZOOM_STEP_METERS) }
    val resetCamera = { cameraRig.resetToDefault(bodyYawRadians) }

    DisposableEffect(driveCallbacks) {
        onDispose {
            driveCallbacks.onTouchJoystickStateChange(TouchJoystickState.NEUTRAL)
            driveCallbacks.onCancelVerticalStep()
        }
    }

    Column(
        modifier = modifier.padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TouchCockpitDrivePadColumn(
                driveState = driveState,
                driveCallbacks = driveCallbacks,
                driveInteractions = driveInteractions,
            )
            ThemedSurface(
                role = ThemedSurfaceRole.PANEL,
                shape = look.panelShape,
                containerColor = cs.surfaceContainerLow,
                tonalElevation = 0.dp,
                shadowElevation = 0.dp,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .clip(look.panelShape)
                    .linkpointFocusable(shape = look.panelShape)
                    .onKeyEvent { event ->
                        if (worldKeyboardFocusActive) return@onKeyEvent false
                        if (event.type != KeyEventType.KeyDown) return@onKeyEvent false
                        when (event.key) {
                            Key.DirectionLeft -> {
                                orbitLeft()
                                true
                            }

                            Key.DirectionRight -> {
                                orbitRight()
                                true
                            }

                            Key.DirectionUp -> {
                                orbitUp()
                                true
                            }

                            Key.DirectionDown -> {
                                orbitDown()
                                true
                            }

                            Key.Plus, Key.Equals -> {
                                zoomIn()
                                true
                            }

                            Key.Minus -> {
                                zoomOut()
                                true
                            }

                            else -> false
                        }
                    }
                    .pointerInput(cameraRig) {
                        detectTransformGestures { _, pan, zoom, _ ->
                            if (abs(pan.x) > 0.01f || abs(pan.y) > 0.01f) {
                                cameraRig.handleTouchDrag(
                                    deltaXPx = pan.x,
                                    deltaYPx = pan.y,
                                )
                            }
                            if (abs(zoom - 1f) > 0.001f) {
                                val deltaMeters = (1f - zoom) * TRACKPAD_PINCH_ZOOM_SENSITIVITY_METERS
                                cameraRig.zoom(deltaMeters)
                            }
                        }
                    }
                    .semantics {
                        contentDescription = trackpadCd
                        customActions = listOf(
                            CustomAccessibilityAction(orbitLeftLabel) {
                                orbitLeft()
                                true
                            },
                            CustomAccessibilityAction(orbitRightLabel) {
                                orbitRight()
                                true
                            },
                            CustomAccessibilityAction(orbitUpLabel) {
                                orbitUp()
                                true
                            },
                            CustomAccessibilityAction(orbitDownLabel) {
                                orbitDown()
                                true
                            },
                            CustomAccessibilityAction(zoomInLabel) {
                                zoomIn()
                                true
                            },
                            CustomAccessibilityAction(zoomOutLabel) {
                                zoomOut()
                                true
                            },
                            CustomAccessibilityAction(resetCameraLabel) {
                                resetCamera()
                                true
                            },
                        )
                    }
                    .testTag("world_touch_cockpit_trackpad_surface"),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(12.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.TouchApp,
                            contentDescription = null,
                            tint = cs.primary,
                            modifier = Modifier.size(28.dp),
                        )
                        Text(
                            text = stringResource(R.string.world_touch_cockpit_trackpad_title),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = cs.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = stringResource(R.string.world_touch_cockpit_trackpad_hint),
                            style = MaterialTheme.typography.bodySmall,
                            color = cs.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = stringResource(
                                if (showWornHuds) {
                                    R.string.world_touch_cockpit_hud_visible_badge
                                } else {
                                    R.string.world_touch_cockpit_hud_free_badge
                                },
                            ),
                            style = MaterialTheme.typography.labelMedium,
                            color = cs.primary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }

        // Integrated locomotion & posture action strip (Jump/Crouch or Up/Down while flying, Fly, Always Run, Ground Sit)
        TouchCockpitPostureRow(
            driveState = driveState,
            driveCallbacks = driveCallbacks,
            driveInteractions = driveInteractions,
            borderWidth = layout.borderWidth.coerceAtLeast(1.dp),
        )

        ThemedFlowActionRow {
            ThemedButton(
                onClick = orbitLeft,
                variant = ThemedButtonVariant.TONAL,
                shape = look.chipShape,
                modifier = Modifier
                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                    .testTag("world_touch_cockpit_orbit_left"),
            ) {
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.size(4.dp))
                Text(orbitLeftLabel, maxLines = 1)
            }
            ThemedButton(
                onClick = orbitRight,
                variant = ThemedButtonVariant.TONAL,
                shape = look.chipShape,
                modifier = Modifier
                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                    .testTag("world_touch_cockpit_orbit_right"),
            ) {
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.size(4.dp))
                Text(orbitRightLabel, maxLines = 1)
            }
            ThemedButton(
                onClick = orbitUp,
                variant = ThemedButtonVariant.TONAL,
                shape = look.chipShape,
                modifier = Modifier
                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                    .testTag("world_touch_cockpit_orbit_up"),
            ) {
                Icon(Icons.Filled.KeyboardArrowUp, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.size(4.dp))
                Text(orbitUpLabel, maxLines = 1)
            }
            ThemedButton(
                onClick = orbitDown,
                variant = ThemedButtonVariant.TONAL,
                shape = look.chipShape,
                modifier = Modifier
                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                    .testTag("world_touch_cockpit_orbit_down"),
            ) {
                Icon(Icons.Filled.KeyboardArrowDown, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.size(4.dp))
                Text(orbitDownLabel, maxLines = 1)
            }
            ThemedButton(
                onClick = zoomIn,
                variant = ThemedButtonVariant.TONAL,
                shape = look.chipShape,
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("world_touch_cockpit_zoom_in"),
            ) {
                Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.size(4.dp))
                Text(zoomInLabel, maxLines = 1)
            }
            ThemedButton(
                onClick = zoomOut,
                variant = ThemedButtonVariant.TONAL,
                shape = look.chipShape,
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("world_touch_cockpit_zoom_out"),
            ) {
                Icon(Icons.Filled.Remove, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.size(4.dp))
                Text(zoomOutLabel, maxLines = 1)
            }
            ThemedButton(
                onClick = { cameraRig.snapToPreset(CameraSnapPreset.BEHIND, bodyYawRadians) },
                variant = ThemedButtonVariant.OUTLINED,
                shape = look.chipShape,
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("world_touch_cockpit_preset_behind"),
            ) {
                Text(stringResource(R.string.world_touch_cockpit_preset_behind), maxLines = 1)
            }
            ThemedButton(
                onClick = { cameraRig.snapToPreset(CameraSnapPreset.FRONT, bodyYawRadians) },
                variant = ThemedButtonVariant.OUTLINED,
                shape = look.chipShape,
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("world_touch_cockpit_preset_front"),
            ) {
                Text(stringResource(R.string.world_touch_cockpit_preset_front), maxLines = 1)
            }
            ThemedButton(
                onClick = { cameraRig.snapToPreset(CameraSnapPreset.OVERHEAD, bodyYawRadians) },
                variant = ThemedButtonVariant.OUTLINED,
                shape = look.chipShape,
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("world_touch_cockpit_preset_overhead"),
            ) {
                Text(stringResource(R.string.world_touch_cockpit_preset_overhead), maxLines = 1)
            }
            ThemedButton(
                onClick = resetCamera,
                variant = ThemedButtonVariant.OUTLINED,
                shape = look.chipShape,
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("world_touch_cockpit_preset_reset"),
            ) {
                Text(resetCameraLabel, maxLines = 1)
            }
        }
    }
}

@Composable
private fun TouchCockpitDrivePadColumn(
    driveState: TouchCockpitDriveState,
    driveCallbacks: TouchCockpitDriveCallbacks,
    driveInteractions: TouchCockpitDriveInteractions,
) {
    val cs = MaterialTheme.colorScheme
    val look = LocalLinkpointLook.current
    val layout = LocalLinkpointLayout.current
    val effectiveHorizontalMode = effectiveJoystickHorizontalMode(
        mode = driveState.camMode,
        preferred = driveState.joystickHorizontalMode,
    )
    val isMouselookStrafeLocked = driveState.camMode == CameraMode.MOUSELOOK
    val isStrafe = effectiveHorizontalMode == JoystickHorizontalMode.STRAFE
    val modeStateText = stringResource(
        if (isStrafe) {
            R.string.world_joystick_mode_strafe
        } else {
            R.string.world_joystick_mode_turn
        },
    )

    Column(
        modifier = Modifier
            .width(156.dp)
            .testTag("world_touch_cockpit_drive_deck"),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ThemedFilledTonalIconButton(
                onClick = {
                    driveCallbacks.onTouchJoystickStateChange(TouchJoystickState.NEUTRAL)
                    driveCallbacks.onToggleMovementStyle()
                },
                shape = look.buttonShape,
                colors = IconButtonDefaults.filledTonalIconButtonColors(
                    containerColor = cs.surfaceContainerHigh,
                    contentColor = cs.onSurface,
                ),
                modifier = Modifier
                    .size(48.dp)
                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                    .border(
                        width = layout.borderWidth.coerceAtLeast(1.dp),
                        color = cs.outlineVariant,
                        shape = look.buttonShape,
                    )
                    .testTag("world_touch_cockpit_movement_style_toggle"),
            ) {
                Icon(
                    imageVector = if (driveState.movementControlStyle == MovementControlStyle.JOYSTICK) {
                        Icons.Filled.ControlCamera
                    } else {
                        Icons.Filled.Gamepad
                    },
                    contentDescription = if (driveState.movementControlStyle == MovementControlStyle.JOYSTICK) {
                        stringResource(R.string.world_touch_joystick_action_switch_dpad)
                    } else {
                        stringResource(R.string.world_touch_joystick_action_switch_joystick)
                    },
                    modifier = Modifier.size(22.dp),
                )
            }
            ThemedFilledTonalIconButton(
                onClick = {
                    if (!isMouselookStrafeLocked) {
                        driveCallbacks.onToggleHorizontalMode()
                    }
                },
                enabled = !isMouselookStrafeLocked,
                shape = look.buttonShape,
                colors = IconButtonDefaults.filledTonalIconButtonColors(
                    containerColor = if (isStrafe) cs.primaryContainer else cs.surfaceContainerHigh,
                    contentColor = if (isStrafe) cs.onPrimaryContainer else cs.onSurface,
                ),
                modifier = Modifier
                    .size(48.dp)
                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                    .border(
                        width = layout.borderWidth.coerceAtLeast(1.dp),
                        color = if (isStrafe) cs.primary else cs.outlineVariant,
                        shape = look.buttonShape,
                    )
                    .semantics { stateDescription = modeStateText }
                    .testTag("world_touch_cockpit_horizontal_mode_toggle"),
            ) {
                Icon(
                    imageVector = if (isStrafe) Icons.Filled.SwapHoriz else Icons.AutoMirrored.Filled.RotateRight,
                    contentDescription = stringResource(
                        when {
                            isMouselookStrafeLocked -> R.string.world_joystick_mode_strafe
                            isStrafe -> R.string.world_joystick_mode_strafe_cd
                            else -> R.string.world_joystick_mode_turn_cd
                        },
                    ),
                    modifier = Modifier.size(22.dp),
                )
            }
        }

        if (driveState.movementControlStyle == MovementControlStyle.JOYSTICK) {
            VirtualTouchJoystick(
                horizontalMode = effectiveHorizontalMode,
                onStateChanged = driveCallbacks.onTouchJoystickStateChange,
                diameter = 136.dp,
                onDiscreteStep = { direction ->
                    when (
                        resolveTouchJoystickDiscreteStep(
                            driveState.camMode,
                            driveState.joystickHorizontalMode,
                            direction,
                        )
                    ) {
                        WorldAction.MOVE_FORWARD -> driveCallbacks.onPulseForwardStep(1)
                        WorldAction.MOVE_BACKWARD -> driveCallbacks.onPulseForwardStep(-1)
                        WorldAction.TURN_LEFT -> driveCallbacks.onPulseTurnStep(1)
                        WorldAction.TURN_RIGHT -> driveCallbacks.onPulseTurnStep(-1)
                        WorldAction.STRAFE_LEFT -> driveCallbacks.onPulseStrafeStep(1)
                        WorldAction.STRAFE_RIGHT -> driveCallbacks.onPulseStrafeStep(-1)
                        else -> Unit
                    }
                },
                onSwitchToDpad = {
                    driveCallbacks.onTouchJoystickStateChange(TouchJoystickState.NEUTRAL)
                    driveCallbacks.onToggleMovementStyle()
                },
            )
        } else {
            val isDpadStrafeMode = isStrafe
            Column(
                modifier = Modifier.testTag("world_touch_cockpit_dpad"),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                TouchCockpitDirectionalButton(
                    icon = Icons.Filled.KeyboardArrowUp,
                    label = stringResource(R.string.world_touch_joystick_action_forward),
                    interactionSource = driveInteractions.forward,
                    onStepClick = { driveCallbacks.onPulseForwardStep(1) },
                    testTag = "world_touch_cockpit_move_forward",
                )
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        TouchCockpitDirectionalButton(
                            icon = if (isDpadStrafeMode) {
                                Icons.Filled.KeyboardDoubleArrowLeft
                            } else {
                                Icons.AutoMirrored.Filled.KeyboardArrowLeft
                            },
                            label = stringResource(
                                if (isDpadStrafeMode) {
                                    R.string.world_touch_joystick_action_strafe_left
                                } else {
                                    R.string.world_touch_joystick_action_turn_left
                                },
                            ),
                            interactionSource = driveInteractions.left,
                            onStepClick = {
                                if (isDpadStrafeMode) {
                                    driveCallbacks.onPulseStrafeStep(1)
                                } else {
                                    driveCallbacks.onPulseTurnStep(1)
                                }
                            },
                            testTag = "world_touch_cockpit_move_left",
                        )
                        Spacer(Modifier.size(48.dp))
                        TouchCockpitDirectionalButton(
                            icon = if (isDpadStrafeMode) {
                                Icons.Filled.KeyboardDoubleArrowRight
                            } else {
                                Icons.AutoMirrored.Filled.KeyboardArrowRight
                            },
                            label = stringResource(
                                if (isDpadStrafeMode) {
                                    R.string.world_touch_joystick_action_strafe_right
                                } else {
                                    R.string.world_touch_joystick_action_turn_right
                                },
                            ),
                            interactionSource = driveInteractions.right,
                            onStepClick = {
                                if (isDpadStrafeMode) {
                                    driveCallbacks.onPulseStrafeStep(-1)
                                } else {
                                    driveCallbacks.onPulseTurnStep(-1)
                                }
                            },
                            testTag = "world_touch_cockpit_move_right",
                        )
                    }
                }
                TouchCockpitDirectionalButton(
                    icon = Icons.Filled.KeyboardArrowDown,
                    label = stringResource(R.string.world_touch_joystick_action_backward),
                    interactionSource = driveInteractions.back,
                    onStepClick = { driveCallbacks.onPulseForwardStep(-1) },
                    testTag = "world_touch_cockpit_move_back",
                )
            }
        }
    }
}

@Composable
private fun TouchCockpitPostureRow(
    driveState: TouchCockpitDriveState,
    driveCallbacks: TouchCockpitDriveCallbacks,
    driveInteractions: TouchCockpitDriveInteractions,
    borderWidth: androidx.compose.ui.unit.Dp,
) {
    val cs = MaterialTheme.colorScheme
    val look = LocalLinkpointLook.current
    val rlvaLockedState = stringResource(R.string.world_rlva_locked_state)

    ThemedFlowActionRow(
        horizontalSpacing = 6.dp,
        verticalSpacing = 6.dp,
    ) {
        if (shouldShowVerticalButtons(driveState.isSeated, driveState.scriptControls)) {
            val useFlightLabels = shouldUseFlightVerticalLabels(
                driveState.isFlying,
                driveState.isSeated,
                driveState.scriptControls,
            )
            val upLabel = stringResource(if (useFlightLabels) R.string.world_world_up else R.string.world_world_jump)
            val downLabel = stringResource(if (useFlightLabels) R.string.world_world_down else R.string.world_world_crouch)
            TouchCockpitVerticalButton(
                label = upLabel,
                interactionSource = driveInteractions.up,
                onStepClick = { driveCallbacks.onPulseVerticalStep(1) },
                onSustainedHoldRelease = driveCallbacks.onCancelVerticalStep,
                testTag = "world_touch_cockpit_move_up",
            )
            TouchCockpitVerticalButton(
                label = downLabel,
                interactionSource = driveInteractions.down,
                onStepClick = { driveCallbacks.onPulseVerticalStep(-1) },
                onSustainedHoldRelease = driveCallbacks.onCancelVerticalStep,
                testTag = "world_touch_cockpit_move_down",
            )
        }

        if (!driveState.isSeated) {
            val flyEnabled = isTheaterFlyEnabled(
                isConnected = driveState.isConnected,
                isFlying = driveState.isFlying,
                rlvaCanFly = driveState.rlvaCanFly,
                parcelAllowsFly = driveState.parcelAllowsFly,
            )
            val flyRlvaLocked = isFlyChipRlvaLocked(
                isFlying = driveState.isFlying,
                rlvaCanFly = driveState.rlvaCanFly,
            )
            val flyContentDescription = if (!driveState.parcelAllowsFly) {
                stringResource(R.string.world_fly_parcel_restricted_cd)
            } else {
                stringResource(R.string.world_world_fly)
            }
            ThemedChip(
                selected = driveState.isFlying,
                enabled = flyEnabled,
                onClick = driveCallbacks.onToggleFly,
                shape = look.chipShape,
                label = { Text(stringResource(R.string.world_world_fly), maxLines = 1) },
                modifier = Modifier
                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                    .semantics {
                        contentDescription = flyContentDescription
                        if (flyRlvaLocked) {
                            stateDescription = rlvaLockedState
                        }
                    }
                    .testTag("world_touch_cockpit_fly_toggle"),
            )
        }

        val runEnabled = driveState.isConnected && driveState.rlvaCanAlwaysRun
        val runStateText = stringResource(
            when {
                !driveState.rlvaCanAlwaysRun -> R.string.world_always_run_state_locked
                driveState.alwaysRun -> R.string.world_always_run_state_on
                else -> R.string.world_always_run_state_off
            },
        )
        Box(modifier = Modifier.size(48.dp)) {
            ThemedFilledTonalIconButton(
                onClick = driveCallbacks.onToggleAlwaysRun,
                enabled = runEnabled,
                shape = look.buttonShape,
                colors = IconButtonDefaults.filledTonalIconButtonColors(
                    containerColor = if (driveState.alwaysRun) cs.primaryContainer else cs.surfaceContainerHigh,
                    contentColor = if (driveState.alwaysRun) cs.onPrimaryContainer else cs.onSurface,
                ),
                modifier = Modifier
                    .size(48.dp)
                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                    .border(
                        width = borderWidth,
                        color = when {
                            !runEnabled -> cs.outlineVariant.copy(alpha = 0.5f)
                            driveState.alwaysRun -> cs.primary
                            else -> cs.outlineVariant
                        },
                        shape = look.buttonShape,
                    )
                    .semantics { stateDescription = runStateText }
                    .testTag("world_touch_cockpit_always_run_toggle"),
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.DirectionsRun,
                    contentDescription = stringResource(
                        when {
                            !driveState.rlvaCanAlwaysRun -> R.string.world_always_run_locked_cd
                            driveState.alwaysRun -> R.string.world_always_run_on_cd
                            else -> R.string.world_always_run_off_cd
                        },
                    ),
                    modifier = Modifier.size(22.dp),
                )
            }
            if (!driveState.rlvaCanAlwaysRun) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .size(16.dp)
                        .background(cs.surfaceContainerHigh, look.badgeShape)
                        .border(1.dp, cs.outlineVariant, look.badgeShape),
                ) {
                    Icon(
                        imageVector = Icons.Filled.Lock,
                        contentDescription = null,
                        tint = cs.tertiary,
                        modifier = Modifier.size(10.dp),
                    )
                }
            }
        }

        if (!driveState.isSeated && !driveState.isGroundSitting && !driveState.isFlying) {
            ThemedChip(
                selected = false,
                enabled = driveState.isConnected && driveState.rlvaCanSitGround,
                onClick = driveCallbacks.onSitOnGround,
                shape = look.chipShape,
                label = { Text(stringResource(R.string.world_world_sit), maxLines = 1) },
                modifier = Modifier
                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                    .semantics {
                        if (!driveState.rlvaCanSitGround) {
                            stateDescription = rlvaLockedState
                        }
                    }
                    .testTag("world_touch_cockpit_sit_ground"),
            )
        }
    }
}

@Composable
private fun TouchCockpitDirectionalButton(
    icon: ImageVector,
    label: String,
    interactionSource: MutableInteractionSource,
    onStepClick: () -> Unit,
    testTag: String,
) {
    val cs = MaterialTheme.colorScheme
    val isPressed by interactionSource.collectIsPressedAsState()
    var pressStartedAtMs by remember { mutableLongStateOf(0L) }
    LaunchedEffect(isPressed) {
        if (isPressed) {
            pressStartedAtMs = SystemClock.uptimeMillis()
        }
    }
    ThemedFilledTonalIconButton(
        onClick = {
            val started = pressStartedAtMs
            pressStartedAtMs = 0L
            if (shouldTriggerTapStepPulse(started, SystemClock.uptimeMillis())) {
                onStepClick()
            }
        },
        interactionSource = interactionSource,
        colors = IconButtonDefaults.filledTonalIconButtonColors(
            containerColor = cs.surfaceContainerHigh,
            contentColor = cs.onSurface,
        ),
        modifier = Modifier
            .size(48.dp)
            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
            .testTag(testTag),
    ) {
        Icon(imageVector = icon, contentDescription = label)
    }
}

@Composable
private fun TouchCockpitVerticalButton(
    label: String,
    interactionSource: MutableInteractionSource,
    onStepClick: () -> Unit,
    onSustainedHoldRelease: () -> Unit,
    testTag: String,
) {
    val look = LocalLinkpointLook.current
    val isPressed by interactionSource.collectIsPressedAsState()
    var pressStartedAtMs by remember { mutableLongStateOf(0L) }
    LaunchedEffect(isPressed) {
        if (isPressed) {
            pressStartedAtMs = SystemClock.uptimeMillis()
        }
    }
    ThemedButton(
        onClick = {
            val started = pressStartedAtMs
            pressStartedAtMs = 0L
            if (shouldTriggerTapStepPulse(started, SystemClock.uptimeMillis())) {
                onStepClick()
            } else {
                onSustainedHoldRelease()
            }
        },
        interactionSource = interactionSource,
        shape = look.chipShape,
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
        modifier = Modifier
            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
            .semantics { contentDescription = label }
            .testTag(testTag),
        variant = ThemedButtonVariant.TONAL,
    ) {
        Text(label, maxLines = 1)
    }
}
