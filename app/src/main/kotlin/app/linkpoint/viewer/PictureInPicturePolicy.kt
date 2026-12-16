package app.linkpoint.viewer

import app.linkpoint.core.model.ConnectionState
import app.linkpoint.viewer.ui.NavDestination

/**
 * Pure, JVM-testable Picture-in-Picture eligibility and viewport lifecycle rules.
 *
 * PiP is only enabled when the resident is actively connected (or reconnecting) on [NavDestination.WORLD],
 * has opted into Picture-in-Picture in Settings, and the device supports Android PiP.
 */
object PictureInPicturePolicy {
    const val ASPECT_RATIO_NUMERATOR = 16
    const val ASPECT_RATIO_DENOMINATOR = 9
    const val ACTION_RESTORE_FULLSCREEN = "app.linkpoint.viewer.action.PIP_RESTORE_FULLSCREEN"
    const val REQ_PIP_RESTORE_FULLSCREEN = 4201

    fun isEligible(
        connectionState: ConnectionState,
        activeAppTab: String,
        settingEnabled: Boolean,
        deviceSupported: Boolean = true,
    ): Boolean {
        if (!deviceSupported || !settingEnabled) return false
        val loggedIn = connectionState == ConnectionState.CONNECTED ||
            connectionState == ConnectionState.RECONNECTING
        if (!loggedIn) return false
        return activeAppTab.equals(NavDestination.WORLD.name, ignoreCase = true)
    }

    /**
     * Determines whether the 3D World viewport should actively render frames.
     *
     * Android moves an Activity in Picture-in-Picture into the `STARTED` (paused, not `RESUMED`)
     * lifecycle state. Keeping rendering active while `isStarted && isInPictureInPictureMode`
     * prevents black/frozen frames in PiP while still stopping cleanly on `ON_STOP`.
     */
    fun shouldRenderWorldViewport(
        isActive: Boolean,
        isResumed: Boolean,
        isStarted: Boolean,
        isInPictureInPictureMode: Boolean,
    ): Boolean = isActive && (isResumed || (isStarted && isInPictureInPictureMode))
}
