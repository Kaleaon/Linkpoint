package app.linkpoint.viewer.ui

import androidx.annotation.StringRes
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsPropertyReceiver
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import app.linkpoint.core.worlds.MoveInput
import app.linkpoint.viewer.R

internal data class PlanetPadDescriptor(
    val glyph: String,
    val contentDescription: String,
    val tag: String,
)

/**
 * Pure, JVM-testable accessibility semantics and pad descriptor helpers for [PlanetScreen]
 * (WCAG 2.2 SC 1.1.1, SC 1.4.4, SC 2.1.1, SC 2.4.7, SC 4.1.2).
 * Hardware keyboard movement and flight actions are handled by `WorldInputController`.
 */
internal object PlanetScreenAccessibility {
    const val TURN_YAW_RATE_RAD_PER_SEC: Double = 1.8
    const val LOOK_PITCH_RATE_RAD_PER_SEC: Double = 1.2
    const val FLY_LABEL: String = "Fly"
    const val FLY_STATE_ON: String = "Flying on"
    const val FLY_STATE_OFF: String = "Flying off"

    val TURN_LEFT_PAD = PlanetPadDescriptor("⟲", "Turn left", "planet_turn_left")
    val TURN_RIGHT_PAD = PlanetPadDescriptor("⟳", "Turn right", "planet_turn_right")
    val LOOK_UP_PAD = PlanetPadDescriptor("Look ↑", "Look up", "planet_look_up")
    val LOOK_DOWN_PAD = PlanetPadDescriptor("Look ↓", "Look down", "planet_look_down")
    val STRAFE_LEFT_PAD = PlanetPadDescriptor("◀", "Strafe left", "planet_strafe_left")
    val STRAFE_RIGHT_PAD = PlanetPadDescriptor("▶", "Strafe right", "planet_strafe_right")
    val MOVE_FORWARD_PAD = PlanetPadDescriptor("▲", "Move forward", "planet_forward")
    val MOVE_BACKWARD_PAD = PlanetPadDescriptor("▼", "Move backward", "planet_back")

    val MOVEMENT_PADS: List<PlanetPadDescriptor> = listOf(
        TURN_LEFT_PAD,
        TURN_RIGHT_PAD,
        LOOK_UP_PAD,
        LOOK_DOWN_PAD,
        STRAFE_LEFT_PAD,
        STRAFE_RIGHT_PAD,
        MOVE_FORWARD_PAD,
        MOVE_BACKWARD_PAD,
    )

    fun viewportContentDescription(planetName: String): String {
        val trimmed = planetName.trim()
        return if (trimmed.isNotEmpty()) {
            "3D planet viewport: $trimmed"
        } else {
            "3D planet viewport"
        }
    }

    /**
     * Localized viewport description resource; the English values match
     * [viewportContentDescription], which stays as the pure-JVM test seam.
     * The named variant takes the trimmed planet name as `%1$s`; the unnamed
     * variant has no placeholder and ignores the extra format argument.
     */
    @StringRes
    fun viewportContentDescriptionRes(planetName: String): Int = if (planetName.trim().isNotEmpty()) {
        R.string.planet_viewport_content_description_named
    } else {
        R.string.planet_viewport_content_description
    }

    fun flyStateDescription(flying: Boolean): String = if (flying) FLY_STATE_ON else FLY_STATE_OFF

    fun buildFlyToggleSemantics(flying: Boolean): SemanticsPropertyReceiver.() -> Unit = {
        role = Role.Switch
        contentDescription = FLY_LABEL
        stateDescription = flyStateDescription(flying)
        toggleableState = ToggleableState(flying)
    }

    fun releaseHeldAxes(input: MoveInput): MoveInput = input.copy(
        strafe = 0.0,
        forward = 0.0,
        yawRate = 0.0,
        pitchRate = 0.0,
        jump = false,
        descend = false,
    )
}
