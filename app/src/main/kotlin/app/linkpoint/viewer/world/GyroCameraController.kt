package app.linkpoint.viewer.world

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.display.DisplayManager
import android.os.Build
import android.view.Display
import android.view.Surface
import app.linkpoint.core.scene.Quat
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.sqrt

/**
 * Dedicated handheld gyroscope camera controller for mono viewport exploration.
 *
 * Binds Android's hardware rotation-vector sensor (`TYPE_GAME_ROTATION_VECTOR` with fallback to
 * `TYPE_ROTATION_VECTOR`) at [SensorManager.SENSOR_DELAY_GAME], remaps sensor axes for the
 * active [Display.rotation], and emits smoothed incremental `(deltaYaw, deltaPitch)` radians in
 * Second Life's Z-up world frame via [onGyroDelta].
 *
 * Isolated from [app.linkpoint.viewer.xr.OpenXrSessionManager] so stereo VR head tracking is
 * never affected.
 */
class GyroCameraController internal constructor(
    private val hasSensor: Boolean,
    private val registerSensor: (SensorEventListener) -> Boolean,
    private val unregisterSensor: (SensorEventListener) -> Unit,
    private val displayRotationProvider: () -> Int,
    private val remapCoordinateSystem: (FloatArray, Int, Int, FloatArray) -> Boolean,
) : SensorEventListener {

    constructor(context: Context) : this(
        sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager,
        context = context,
    )

    private constructor(
        sensorManager: SensorManager?,
        context: Context,
    ) : this(
        hasSensor = resolveRotationSensor(sensorManager) != null,
        registerSensor = { listener ->
            val sensor = resolveRotationSensor(sensorManager)
            if (sensorManager != null && sensor != null) {
                sensorManager.registerListener(listener, sensor, SensorManager.SENSOR_DELAY_GAME)
            } else {
                false
            }
        },
        unregisterSensor = { listener ->
            sensorManager?.unregisterListener(listener)
        },
        displayRotationProvider = { resolveDisplayRotation(context) },
        remapCoordinateSystem = { inR, axisX, axisY, outR ->
            SensorManager.remapCoordinateSystem(inR, axisX, axisY, outR)
        },
    )

    /** True when the device exposes a hardware/fused rotation-vector sensor. */
    val hasRotationSensor: Boolean get() = hasSensor

    /** True while actively registered with [SensorManager]. */
    @Volatile
    var isTracking: Boolean = false
        private set

    /** Callback receiving incremental `(deltaYaw, deltaPitch)` radians on each sensor update. */
    @Volatile
    var onGyroDelta: ((deltaYaw: Float, deltaPitch: Float) -> Unit)? = null

    /** Callback invoked after [recenter] resets the sensor baseline. */
    @Volatile
    var onRecenter: (() -> Unit)? = null

    private val lock = Any()
    private val rawMatrix = FloatArray(9)
    private val remappedMatrix = FloatArray(9)

    @Volatile
    private var referenceOrientationInv: Quat? = null

    @Volatile
    private var lastRemappedQuat: Quat = Quat.IDENTITY

    @Volatile
    private var currentRelativeQuat: Quat = Quat.IDENTITY

    private var lastYaw: Float? = null
    private var lastPitch: Float? = null
    private var lastDisplayRotation: Int = -1
    private var smoothedDeltaYaw: Float = 0f
    private var smoothedDeltaPitch: Float = 0f

    /** Current orientation relative to the most recent [recenter] reference pose. */
    val relativeOrientation: Quat
        get() = currentRelativeQuat

    /** Register the rotation-vector listener if available and not already active. */
    fun startTracking() {
        synchronized(lock) {
            if (isTracking || !hasSensor) return
            resetBaselineLocked()
            val registered = registerSensor(this)
            isTracking = registered
        }
    }

    /** Unregister the rotation-vector listener and clear transient filter state. */
    fun stopTracking() {
        synchronized(lock) {
            if (!isTracking) return
            isTracking = false
            unregisterSensor(this)
            resetBaselineLocked()
        }
    }

    /** Zero the sensor reference quaternion immediately so the current device pose is neutral. */
    fun recenter() {
        synchronized(lock) {
            referenceOrientationInv = lastRemappedQuat.inverse()
            currentRelativeQuat = Quat.IDENTITY
            lastYaw = null
            lastPitch = null
            smoothedDeltaYaw = 0f
            smoothedDeltaPitch = 0f
        }
        onRecenter?.invoke()
    }

    override fun onSensorChanged(event: SensorEvent) {
        if (!isTracking) return
        SensorManager.getRotationMatrixFromVector(rawMatrix, event.values)
        val rotation = displayRotationProvider()
        processRotationMatrix(rawMatrix, rotation)
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    /**
     * Pure JVM-testable entry point: remaps [rotationMatrix] for [displayRotation], updates the
     * reference quaternion, computes deadzoned + smoothed incremental yaw/pitch deltas, and
     * dispatches them to [onGyroDelta].
     */
    internal fun processRotationMatrix(rotationMatrix: FloatArray, displayRotation: Int) {
        if (rotationMatrix.size < 9) return
        val deltaToDispatch: Pair<Float, Float>? = synchronized(lock) {
            if (!isTracking) return@synchronized null

            val (axisX, axisY) = axesForDisplayRotation(displayRotation)
            if (!remapCoordinateSystem(rotationMatrix, axisX, axisY, remappedMatrix)) {
                return@synchronized null
            }

            val currentQuat = matrixToQuat(remappedMatrix)
            lastRemappedQuat = currentQuat

            if (lastDisplayRotation != displayRotation) {
                lastDisplayRotation = displayRotation
                referenceOrientationInv = currentQuat.inverse()
                currentRelativeQuat = Quat.IDENTITY
                lastYaw = null
                lastPitch = null
                smoothedDeltaYaw = 0f
                smoothedDeltaPitch = 0f
            }

            val invRef = referenceOrientationInv ?: currentQuat.inverse().also { referenceOrientationInv = it }
            currentRelativeQuat = (invRef * currentQuat).normalized()

            val (yaw, pitch, horizontalMag) = extractYawPitch(remappedMatrix)
            val prevYaw = lastYaw
            val prevPitch = lastPitch
            lastYaw = yaw
            lastPitch = pitch

            if (prevYaw == null || prevPitch == null) {
                return@synchronized null
            }

            val rawDeltaYaw = if (horizontalMag < ZENITH_HORIZONTAL_EPSILON) {
                0f
            } else {
                wrapAngleRad(yaw - prevYaw)
            }
            val rawDeltaPitch = pitch - prevPitch

            val deadzonedYaw = if (abs(rawDeltaYaw) < DEADZONE_RAD) 0f else rawDeltaYaw
            val deadzonedPitch = if (abs(rawDeltaPitch) < DEADZONE_RAD) 0f else rawDeltaPitch

            smoothedDeltaYaw += SMOOTHING_ALPHA * (deadzonedYaw - smoothedDeltaYaw)
            smoothedDeltaPitch += SMOOTHING_ALPHA * (deadzonedPitch - smoothedDeltaPitch)

            if (abs(smoothedDeltaYaw) < SETTLE_EPSILON_RAD) smoothedDeltaYaw = 0f
            if (abs(smoothedDeltaPitch) < SETTLE_EPSILON_RAD) smoothedDeltaPitch = 0f

            val clampedYaw = smoothedDeltaYaw.coerceIn(-MAX_STEP_RAD, MAX_STEP_RAD)
            val clampedPitch = smoothedDeltaPitch.coerceIn(-MAX_STEP_RAD, MAX_STEP_RAD)
            if (clampedYaw == 0f && clampedPitch == 0f) {
                null
            } else {
                clampedYaw to clampedPitch
            }
        }

        if (deltaToDispatch != null) {
            onGyroDelta?.invoke(deltaToDispatch.first, deltaToDispatch.second)
        }
    }

    private fun resetBaselineLocked() {
        referenceOrientationInv = null
        lastRemappedQuat = Quat.IDENTITY
        currentRelativeQuat = Quat.IDENTITY
        lastYaw = null
        lastPitch = null
        lastDisplayRotation = -1
        smoothedDeltaYaw = 0f
        smoothedDeltaPitch = 0f
    }

    internal data class YawPitchSample(
        val yawRad: Float,
        val pitchRad: Float,
        val horizontalMagnitude: Float,
    )

    companion object {
        /** Tremor deadzone (~0.086 deg) to suppress micro-jitter when holding the phone still. */
        internal const val DEADZONE_RAD = 0.0015f

        /** Exponential low-pass smoothing factor for incremental deltas (0..1]. */
        internal const val SMOOTHING_ALPHA = 0.35f

        /** Below this residual smoothed delta, snap to zero to avoid asymptotic tail drift. */
        internal const val SETTLE_EPSILON_RAD = 1e-4f

        /** Maximum per-sample angle step (~20 deg) to reject sudden sensor glitches. */
        internal const val MAX_STEP_RAD = 0.35f

        /** Minimum horizontal look-vector magnitude before freezing yaw near zenith/nadir. */
        internal const val ZENITH_HORIZONTAL_EPSILON = 0.08f

        internal fun resolveRotationSensor(sensorManager: SensorManager?): Sensor? = sensorManager?.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR)
            ?: sensorManager?.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)

        private fun resolveDisplayRotation(context: Context): Int {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val ctxRotation = runCatching { context.display.rotation }.getOrNull()
                if (ctxRotation != null) return ctxRotation
            }
            val displayManager = context.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager
            return displayManager?.getDisplay(Display.DEFAULT_DISPLAY)?.rotation ?: Surface.ROTATION_0
        }

        /**
         * Map Android [Surface] display rotation constants to the `(X, Y)` axis pair required by
         * [SensorManager.remapCoordinateSystem].
         */
        internal fun axesForDisplayRotation(displayRotation: Int): Pair<Int, Int> = when (displayRotation) {
            Surface.ROTATION_90 -> SensorManager.AXIS_Y to SensorManager.AXIS_MINUS_X
            Surface.ROTATION_180 -> SensorManager.AXIS_MINUS_X to SensorManager.AXIS_MINUS_Y
            Surface.ROTATION_270 -> SensorManager.AXIS_MINUS_Y to SensorManager.AXIS_X
            else -> SensorManager.AXIS_X to SensorManager.AXIS_Y
        }

        /**
         * Pure-JVM implementation of [SensorManager.remapCoordinateSystem] for 3x3 row-major
         * rotation matrices, matching Android's axis semantics for unit tests.
         */
        internal fun remapMatrixSoftware(
            inR: FloatArray,
            axisX: Int,
            axisY: Int,
            outR: FloatArray,
        ): Boolean {
            if (inR.size < 9 || outR.size < 9) return false
            val xAxis = axisX and 0x7F
            val yAxis = axisY and 0x7F
            if (xAxis !in 1..3 || yAxis !in 1..3 || xAxis == yAxis) return false

            val xSign = if ((axisX and 0x80) != 0) -1f else 1f
            val ySign = if ((axisY and 0x80) != 0) -1f else 1f
            val zAxis = 6 - xAxis - yAxis // Remaining axis in {1, 2, 3}

            // Determine Z sign from right-hand rule: (xSign * e_xAxis) x (ySign * e_yAxis)
            val cyclicSign = if ((xAxis % 3) + 1 == yAxis) 1f else -1f
            val zSign = xSign * ySign * cyclicSign

            val colForOriginal = intArrayOf(xAxis - 1, yAxis - 1, zAxis - 1)
            val signForOriginal = floatArrayOf(xSign, ySign, zSign)

            val tmp = FloatArray(9)
            for (row in 0 until 3) {
                for (origCol in 0 until 3) {
                    val destCol = colForOriginal[origCol]
                    tmp[row * 3 + destCol] = inR[row * 3 + origCol] * signForOriginal[origCol]
                }
            }
            System.arraycopy(tmp, 0, outR, 0, 9)
            return true
        }

        /**
         * Extract Second Life Z-up yaw and pitch from a screen-remapped 3x3 ENU rotation matrix.
         *
         * The camera forward vector in screen coordinates is `(0, 0, -1)` (pointing through the
         * back of the device into the world), which maps to `(-R[2], -R[5], -R[8])` in world ENU.
         * Increasing yaw rotates CCW around +Z (looking left); increasing pitch tilts upward.
         */
        internal fun extractYawPitch(remappedMatrix: FloatArray): YawPitchSample {
            val fwdX = -remappedMatrix[2]
            val fwdY = -remappedMatrix[5]
            val fwdZ = -remappedMatrix[8]
            val horiz = hypot(fwdX, fwdY)
            val yaw = atan2(fwdY, fwdX)
            val pitch = asin(fwdZ.coerceIn(-1f, 1f))
            return YawPitchSample(yawRad = yaw, pitchRad = pitch, horizontalMagnitude = horiz)
        }

        /** Convert a 3x3 row-major rotation matrix to a unit [Quat]. */
        internal fun matrixToQuat(m: FloatArray): Quat {
            val m00 = m[0]
            val m01 = m[1]
            val m02 = m[2]
            val m10 = m[3]
            val m11 = m[4]
            val m12 = m[5]
            val m20 = m[6]
            val m21 = m[7]
            val m22 = m[8]

            val trace = m00 + m11 + m22
            return when {
                trace > 0f -> {
                    val s = sqrt(trace + 1f) * 2f
                    Quat(
                        x = (m21 - m12) / s,
                        y = (m02 - m20) / s,
                        z = (m10 - m01) / s,
                        w = 0.25f * s,
                    ).normalized()
                }

                m00 > m11 && m00 > m22 -> {
                    val s = sqrt(1f + m00 - m11 - m22) * 2f
                    Quat(
                        x = 0.25f * s,
                        y = (m01 + m10) / s,
                        z = (m02 + m20) / s,
                        w = (m21 - m12) / s,
                    ).normalized()
                }

                m11 > m22 -> {
                    val s = sqrt(1f + m11 - m00 - m22) * 2f
                    Quat(
                        x = (m01 + m10) / s,
                        y = 0.25f * s,
                        z = (m12 + m21) / s,
                        w = (m02 - m20) / s,
                    ).normalized()
                }

                else -> {
                    val s = sqrt(1f + m22 - m00 - m11) * 2f
                    Quat(
                        x = (m02 + m20) / s,
                        y = (m12 + m21) / s,
                        z = 0.25f * s,
                        w = (m10 - m01) / s,
                    ).normalized()
                }
            }
        }

        internal fun wrapAngleRad(angle: Float): Float {
            var a = angle
            val twoPi = (2.0 * PI).toFloat()
            val pi = PI.toFloat()
            while (a > pi) a -= twoPi
            while (a < -pi) a += twoPi
            return a
        }
    }
}
