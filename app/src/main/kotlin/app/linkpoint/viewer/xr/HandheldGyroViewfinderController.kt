package app.linkpoint.viewer.xr

import android.content.Context
import android.hardware.SensorManager
import android.hardware.display.DisplayManager
import android.view.Display
import android.view.Surface
import app.linkpoint.core.scene.Quat
import app.linkpoint.core.scene.Vec3
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.PI
import kotlin.math.asin
import kotlin.math.atan2

/** Camera-space orientation delta produced by [HandheldGyroViewfinderController]. */
data class GyroCameraDelta(
    /** Horizontal pan delta in radians (positive turns left / CCW around +Z). */
    val deltaYawRad: Float = 0f,
    /** Vertical tilt delta in radians (positive tilts camera upward). */
    val deltaPitchRad: Float = 0f,
    /** Optional Dutch-angle roll delta in degrees (positive tilts clockwise). */
    val deltaRollDeg: Float = 0f,
) {
    companion object {
        val ZERO = GyroCameraDelta()
    }
}

/** Reactive UI state for the Phototools handheld Gyro Viewfinder. */
data class GyroViewfinderState(
    val hasSensor: Boolean = false,
    val enabled: Boolean = false,
    val locked: Boolean = false,
    val trackingActive: Boolean = false,
    val sensitivity: Float = HandheldGyroViewfinderController.DEFAULT_SENSITIVITY,
    val dutchRollEnabled: Boolean = false,
    val deltaYawDeg: Float = 0f,
    val deltaPitchDeg: Float = 0f,
    val deltaRollDeg: Float = 0f,
)

/**
 * Reusable handheld gyro viewfinder controller for Phototools photography.
 *
 * Consumes normalized unit quaternions from [RotationVectorSensorStream] (reusing the same
 * `TYPE_GAME_ROTATION_VECTOR` / `TYPE_ROTATION_VECTOR` pipeline as [OpenXrSessionManager]),
 * remaps device-local deltas into the current display rotation (`Surface.ROTATION_0/90/180/270`),
 * applies a SLERP low-pass filter to attenuate hand tremor, scales by configurable sensitivity
 * (`0.5x`–`2.0x`), and emits [GyroCameraDelta] updates for [app.linkpoint.core.scene.CameraRig].
 */
class HandheldGyroViewfinderController internal constructor(
    val hasSensor: Boolean,
    private val displayRotationProvider: () -> Int = { Surface.ROTATION_0 },
    private val onStartSensor: (((Quat) -> Unit) -> Boolean)? = null,
    private val onStopSensor: (() -> Unit)? = null,
    smoothingAlpha: Float = DEFAULT_SMOOTHING_ALPHA,
) {
    /** Production Android constructor backed by [RotationVectorSensorStream] and [DisplayManager]. */
    constructor(
        context: Context,
        sensorStream: RotationVectorSensorStream = RotationVectorSensorStream(context),
        displayRotationProvider: () -> Int = { resolveDisplayRotation(context) },
        smoothingAlpha: Float = DEFAULT_SMOOTHING_ALPHA,
    ) : this(
        hasSensor = sensorStream.hasRotationSensor,
        displayRotationProvider = displayRotationProvider,
        onStartSensor = { cb -> sensorStream.start(SensorManager.SENSOR_DELAY_GAME, cb) },
        onStopSensor = { sensorStream.stop() },
        smoothingAlpha = smoothingAlpha,
    )

    private val _state = MutableStateFlow(GyroViewfinderState(hasSensor = hasSensor))
    val state: StateFlow<GyroViewfinderState> = _state.asStateFlow()

    @Volatile
    var smoothingAlpha: Float = smoothingAlpha.coerceIn(MIN_SMOOTHING_ALPHA, MAX_SMOOTHING_ALPHA)
        set(value) {
            field = if (value.isFinite()) value.coerceIn(MIN_SMOOTHING_ALPHA, MAX_SMOOTHING_ALPHA) else DEFAULT_SMOOTHING_ALPHA
        }

    @Volatile
    var onCameraDelta: ((GyroCameraDelta, Boolean) -> Unit)? = null

    @Volatile
    private var baseOrientationInv: Quat? = null

    @Volatile
    private var lastRawQuat: Quat = Quat.IDENTITY

    @Volatile
    private var smoothedDeltaQuat: Quat = Quat.IDENTITY

    @Volatile
    private var sensorRegistered = false

    val isSensorRegistered: Boolean
        get() = sensorRegistered

    val smoothedDelta: Quat
        get() = smoothedDeltaQuat

    /** Toggle Gyro Viewfinder on/off. Disabled automatically when [hasSensor] is false. */
    fun setEnabled(enabled: Boolean) {
        val nextEnabled = enabled && hasSensor
        if (!nextEnabled) {
            stopTracking()
            _state.value = _state.value.copy(
                enabled = false,
                locked = false,
                trackingActive = false,
                deltaYawDeg = 0f,
                deltaPitchDeg = 0f,
                deltaRollDeg = 0f,
            )
        } else {
            _state.value = _state.value.copy(enabled = true)
        }
    }

    /**
     * Freeze or unfreeze framing. While locked, sensor registration is paused so photographers can
     * tap the shutter without shifting the camera; unlocking resets the sensor baseline so aiming
     * resumes smoothly from the frozen pose.
     */
    fun setLocked(locked: Boolean) {
        val current = _state.value
        if (!current.enabled) return
        if (current.locked == locked) return
        if (locked) {
            stopTracking()
            _state.value = current.copy(locked = true, trackingActive = false)
        } else {
            baseOrientationInv = null
            smoothedDeltaQuat = Quat.IDENTITY
            _state.value = current.copy(
                locked = false,
                deltaYawDeg = 0f,
                deltaPitchDeg = 0f,
                deltaRollDeg = 0f,
            )
        }
    }

    /** Adjust aiming sensitivity multiplier in `[0.5f, 2.0f]`. */
    fun setSensitivity(multiplier: Float) {
        val clamped = clampSensitivity(multiplier)
        _state.value = _state.value.copy(sensitivity = clamped)
    }

    /** Toggle optional Dutch-angle roll mapping onto camera roll. */
    fun setDutchRollEnabled(enabled: Boolean) {
        _state.value = _state.value.copy(dutchRollEnabled = enabled)
        if (!enabled) {
            _state.value = _state.value.copy(deltaRollDeg = 0f)
        }
    }

    /**
     * Synchronize hardware sensor registration with UI/activity lifecycle.
     *
     * Sensor registration is active only when [canTrack] is true (drawer open, activity resumed,
     * world active) AND viewfinder is [GyroViewfinderState.enabled] AND not [GyroViewfinderState.locked].
     */
    fun syncTracking(canTrack: Boolean) {
        val current = _state.value
        val shouldTrack = hasSensor && canTrack && current.enabled && !current.locked
        if (shouldTrack) {
            startTracking()
        } else {
            stopTracking()
        }
    }

    /** Register the hardware sensor listener and reset the delta baseline. */
    fun startTracking() {
        if (!hasSensor || sensorRegistered) return
        baseOrientationInv = null
        smoothedDeltaQuat = Quat.IDENTITY
        val registered = onStartSensor?.invoke(::processRawQuaternion) ?: true
        sensorRegistered = registered
        _state.value = _state.value.copy(trackingActive = registered)
    }

    /** Unregister the hardware sensor listener to conserve battery. */
    fun stopTracking() {
        if (!sensorRegistered) {
            if (_state.value.trackingActive) {
                _state.value = _state.value.copy(trackingActive = false)
            }
            return
        }
        sensorRegistered = false
        onStopSensor?.invoke()
        _state.value = _state.value.copy(trackingActive = false)
    }

    /**
     * Zero the current handheld orientation so the phone's current direction becomes the center
     * `(0°, 0°, 0°)` delta and resets the SLERP filter state immediately.
     */
    fun recenter() {
        baseOrientationInv = lastRawQuat.inverse()
        smoothedDeltaQuat = Quat.IDENTITY
        val current = _state.value
        _state.value = current.copy(
            deltaYawDeg = 0f,
            deltaPitchDeg = 0f,
            deltaRollDeg = 0f,
        )
        if (current.enabled && !current.locked) {
            onCameraDelta?.invoke(GyroCameraDelta.ZERO, current.dutchRollEnabled)
        }
    }

    /**
     * Feed one normalized raw device orientation quaternion through baseline subtraction,
     * display-rotation remapping, SLERP low-pass filtering, and camera delta extraction.
     *
     * Exposed as `internal` for deterministic JVM unit testing.
     */
    internal fun processRawQuaternion(rawQuat: Quat): GyroCameraDelta? {
        val current = _state.value
        if (!current.enabled || current.locked || !sensorRegistered) return null
        val raw = rawQuat.normalized()
        lastRawQuat = raw
        val invBase = baseOrientationInv ?: raw.inverse().also {
            baseOrientationInv = it
            smoothedDeltaQuat = Quat.IDENTITY
        }
        val rawLocalDelta = (invBase * raw).normalized()
        val displayDelta = remapDeltaToDisplayFrame(rawLocalDelta, displayRotationProvider())
        val smoothed = Quat.slerp(smoothedDeltaQuat, displayDelta, smoothingAlpha)
        smoothedDeltaQuat = smoothed

        val delta = extractCameraDelta(
            displayDelta = smoothed,
            sensitivity = current.sensitivity,
            includeDutchRoll = current.dutchRollEnabled,
        )
        val radToDeg = (180.0 / PI).toFloat()
        _state.value = current.copy(
            trackingActive = true,
            deltaYawDeg = delta.deltaYawRad * radToDeg,
            deltaPitchDeg = delta.deltaPitchRad * radToDeg,
            deltaRollDeg = if (current.dutchRollEnabled) delta.deltaRollDeg else 0f,
        )
        onCameraDelta?.invoke(delta, current.dutchRollEnabled)
        return delta
    }

    companion object {
        const val MIN_SENSITIVITY = 0.5f
        const val MAX_SENSITIVITY = 2.0f
        const val DEFAULT_SENSITIVITY = 1.0f
        const val MIN_SMOOTHING_ALPHA = 0.05f
        const val MAX_SMOOTHING_ALPHA = 1.0f
        const val DEFAULT_SMOOTHING_ALPHA = 0.28f

        fun clampSensitivity(value: Float): Float = if (value.isFinite()) value.coerceIn(MIN_SENSITIVITY, MAX_SENSITIVITY) else DEFAULT_SENSITIVITY

        /**
         * Remap a device-local delta quaternion into the active display frame for
         * [Surface.ROTATION_0], [Surface.ROTATION_90], [Surface.ROTATION_180], or [Surface.ROTATION_270].
         *
         * Because display rotation is a pure Z-axis rotation in device coordinates, conjugating
         * `q_disp = q_remap * q_dev * q_remap^-1` rotates the quaternion's vector part `(x, y, z)`
         * in the XY plane while leaving `z` and `w` unchanged.
         */
        fun remapDeltaToDisplayFrame(deviceLocalDelta: Quat, surfaceRotation: Int): Quat {
            val q = deviceLocalDelta.normalized()
            return when (surfaceRotation) {
                Surface.ROTATION_90 -> Quat(-q.y, q.x, q.z, q.w)
                Surface.ROTATION_180 -> Quat(-q.x, -q.y, q.z, q.w)
                Surface.ROTATION_270 -> Quat(q.y, -q.x, q.z, q.w)
                else -> q
            }
        }

        /**
         * Decompose a display-frame delta quaternion (`+X` right, `+Y` up, `+Z` out of screen)
         * into camera `(deltaYawRad, deltaPitchRad, deltaRollDeg)` using intrinsic Y-X-Z order
         * and apply [sensitivity] scaling.
         */
        fun extractCameraDelta(
            displayDelta: Quat,
            sensitivity: Float = DEFAULT_SENSITIVITY,
            includeDutchRoll: Boolean = false,
        ): GyroCameraDelta {
            val q = displayDelta.normalized()
            val scale = clampSensitivity(sensitivity)
            // Camera looks along display -Z; +X is right, +Y is up.
            val fwd = q.rotate(Vec3(0f, 0f, -1f))
            val yawRad = atan2(-fwd.x, -fwd.z) * scale
            val pitchRad = asin(fwd.y.coerceIn(-1f, 1f)) * scale
            val rollDeg = if (includeDutchRoll) {
                val right = q.rotate(Vec3(1f, 0f, 0f))
                val up = q.rotate(Vec3(0f, 1f, 0f))
                // Clockwise phone roll is a negative rotation around +Z, mapping to positive camera roll.
                val rollRad = -atan2(right.y, up.y)
                (rollRad * (180.0 / PI).toFloat()) * scale
            } else {
                0f
            }
            return GyroCameraDelta(
                deltaYawRad = yawRad,
                deltaPitchRad = pitchRad,
                deltaRollDeg = rollDeg,
            )
        }

        private fun resolveDisplayRotation(context: Context): Int {
            val dm = context.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager
            return dm?.getDisplay(Display.DEFAULT_DISPLAY)?.rotation ?: Surface.ROTATION_0
        }
    }
}
