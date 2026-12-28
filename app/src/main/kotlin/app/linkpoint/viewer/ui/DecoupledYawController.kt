package app.linkpoint.viewer.ui

import app.linkpoint.core.scene.CameraRig
import kotlin.math.abs

internal const val ANALOG_TURN_THRESHOLD = 0.01f

internal fun analogTurnDirection(turnRate: Float): Int = when {
    turnRate > ANALOG_TURN_THRESHOLD -> 1
    turnRate < -ANALOG_TURN_THRESHOLD -> -1
    else -> 0
}

/**
 * Persists accumulated decoupled avatar yaw across 16ms/33ms control ticks in [WorldScreen]
 * so intermediate ticks between 96ms simulator dispatches are never discarded, and discrete
 * turn pulses apply deltas without zeroing active forward/strafe/vertical movement.
 */
internal class DecoupledYawAccumulator(initialYaw: Float = 0f) {
    var yaw: Float = CameraRig.wrapAngle(initialYaw)
        private set
    private var lastSyncedSessionYaw: Float = yaw
    private var hasUnflushedDelta: Boolean = false

    fun reset(sessionBodyYaw: Float) {
        val wrapped = CameraRig.wrapAngle(sessionBodyYaw)
        yaw = wrapped
        lastSyncedSessionYaw = wrapped
        hasUnflushedDelta = false
    }

    fun applyPulse(deltaYaw: Float, sessionBodyYaw: Float): Float {
        syncExternalIfChanged(sessionBodyYaw)
        if (deltaYaw != 0f) {
            yaw = CameraRig.wrapAngle(yaw + deltaYaw)
            hasUnflushedDelta = true
        }
        return yaw
    }

    fun step(
        sessionBodyYaw: Float,
        coupled: Boolean,
        activeTurnRate: Float,
        turnSpeedRadPerSec: Float,
        dt: Float,
        decoupledTurnActive: Boolean,
    ): Float {
        val wrappedSession = CameraRig.wrapAngle(sessionBodyYaw)
        val externalChanged = abs(CameraRig.wrapAngle(wrappedSession - lastSyncedSessionYaw)) > 1e-4f
        if (coupled || externalChanged) {
            yaw = wrappedSession
            lastSyncedSessionYaw = wrappedSession
            hasUnflushedDelta = false
            return yaw
        }
        if (!decoupledTurnActive && !hasUnflushedDelta) {
            yaw = wrappedSession
            lastSyncedSessionYaw = wrappedSession
            return yaw
        }
        if (abs(activeTurnRate) > ANALOG_TURN_THRESHOLD) {
            yaw = CameraRig.wrapAngle(yaw + activeTurnRate * turnSpeedRadPerSec * dt)
            hasUnflushedDelta = true
        }
        return yaw
    }

    fun onDispatched(dispatchedYaw: Float) {
        val wrapped = CameraRig.wrapAngle(dispatchedYaw)
        lastSyncedSessionYaw = wrapped
        hasUnflushedDelta = false
    }

    private fun syncExternalIfChanged(sessionBodyYaw: Float) {
        val wrappedSession = CameraRig.wrapAngle(sessionBodyYaw)
        if (abs(CameraRig.wrapAngle(wrappedSession - lastSyncedSessionYaw)) > 1e-4f) {
            yaw = wrappedSession
            lastSyncedSessionYaw = wrappedSession
            hasUnflushedDelta = false
        }
    }
}
