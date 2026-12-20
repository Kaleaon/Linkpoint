package app.linkpoint.viewer.audio

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.media.AudioManager
import android.os.Build
import android.util.Log
import androidx.annotation.RequiresApi
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Optional Android 13+ (API 33 / Tiramisu) head-tracking listener that feeds relative head
 * orientation deltas `(qx, qy, qz, qw)` into [app.linkpoint.core.audio.BinauralHrtfMixer].
 *
 * Uses [Sensor.TYPE_HEAD_TRACKER] (both default and dynamic Bluetooth spatial-audio sensors via
 * [SensorManager.DynamicSensorCallback]). On devices below Android 13 or without a head-tracker
 * sensor, this is a safe no-op and software binaural HRTF rendering continues normally.
 */
internal class AndroidHeadTracker(
    private val context: Context,
    private val onDeltaQuaternion: (qx: Float, qy: Float, qz: Float, qw: Float) -> Unit,
    private val onSensorActiveChanged: (Boolean) -> Unit = {},
) : AndroidSoundBackend.HeadTrackerHandle {

    private var activeDelegate: Api33HeadTracker? = null

    override fun start() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        if (activeDelegate != null) return
        val delegate = Api33HeadTracker(context, onDeltaQuaternion, onSensorActiveChanged)
        if (delegate.start()) {
            activeDelegate = delegate
        }
    }

    override fun recenter() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            activeDelegate?.recenter()
        }
    }

    override fun stop() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            activeDelegate?.stop()
        }
        activeDelegate = null
        onSensorActiveChanged(false)
    }

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private class Api33HeadTracker(
        context: Context,
        private val onDeltaQuaternion: (qx: Float, qy: Float, qz: Float, qw: Float) -> Unit,
        private val onSensorActiveChanged: (Boolean) -> Unit,
    ) : SensorEventListener {
        private val sensorManager = context.getSystemService(SensorManager::class.java)
        private val audioManager = context.getSystemService(AudioManager::class.java)
        private var registeredSensor: Sensor? = null
        private var dynamicCallback: SensorManager.DynamicSensorCallback? = null

        @Volatile private var hasReference = false
        private var refQx = 0f
        private var refQy = 0f
        private var refQz = 0f
        private var refQw = 1f

        fun start(): Boolean {
            val sm = sensorManager ?: return false
            val spatializerHeadTrackerAvailable = runCatching {
                audioManager?.spatializer?.isHeadTrackerAvailable == true
            }.getOrDefault(false)

            val sensor = sm.getDefaultSensor(Sensor.TYPE_HEAD_TRACKER)
                ?: sm.getDynamicSensorList(Sensor.TYPE_HEAD_TRACKER).firstOrNull()
            if (sensor != null) {
                attachSensor(sm, sensor)
            } else if (spatializerHeadTrackerAvailable) {
                Log.d(TAG, "Spatializer reports head tracker available; awaiting dynamic TYPE_HEAD_TRACKER sensor")
            }

            if (sm.isDynamicSensorDiscoverySupported) {
                val cb = object : SensorManager.DynamicSensorCallback() {
                    override fun onDynamicSensorConnected(connected: Sensor) {
                        if (connected.type == Sensor.TYPE_HEAD_TRACKER && registeredSensor == null) {
                            attachSensor(sm, connected)
                        }
                    }

                    override fun onDynamicSensorDisconnected(disconnected: Sensor) {
                        if (disconnected == registeredSensor) {
                            sm.unregisterListener(this@Api33HeadTracker, disconnected)
                            registeredSensor = null
                            hasReference = false
                            onSensorActiveChanged(false)
                            onDeltaQuaternion(0f, 0f, 0f, 1f)
                        }
                    }
                }
                dynamicCallback = cb
                sm.registerDynamicSensorCallback(cb)
            }

            return registeredSensor != null || dynamicCallback != null
        }

        private fun attachSensor(sm: SensorManager, sensor: Sensor) {
            hasReference = false
            val ok = runCatching {
                sm.registerListener(this, sensor, SensorManager.SENSOR_DELAY_GAME)
            }.getOrDefault(false)
            if (ok) {
                registeredSensor = sensor
                onSensorActiveChanged(true)
            }
        }

        fun recenter() {
            hasReference = false
            onDeltaQuaternion(0f, 0f, 0f, 1f)
        }

        fun stop() {
            val sm = sensorManager ?: return
            registeredSensor?.let {
                val _ = runCatching { sm.unregisterListener(this, it) }
                registeredSensor = null
            }
            dynamicCallback?.let {
                val _ = runCatching { sm.unregisterDynamicSensorCallback(it) }
                dynamicCallback = null
            }
            hasReference = false
            onSensorActiveChanged(false)
            onDeltaQuaternion(0f, 0f, 0f, 1f)
        }

        override fun onSensorChanged(event: SensorEvent) {
            if (event.sensor.type != Sensor.TYPE_HEAD_TRACKER || event.values.size < 3) return
            val rx = event.values[0]
            val ry = event.values[1]
            val rz = event.values[2]
            if (!rx.isFinite() || !ry.isFinite() || !rz.isFinite()) return

            // TYPE_HEAD_TRACKER values[0..2] form a rotation vector (axis * angle in radians).
            val angle = sqrt(rx * rx + ry * ry + rz * rz)
            val qx: Float
            val qy: Float
            val qz: Float
            val qw: Float
            if (angle > 1e-6f) {
                val half = angle * 0.5f
                val s = sin(half) / angle
                qx = rx * s
                qy = ry * s
                qz = rz * s
                qw = cos(half)
            } else {
                qx = 0f
                qy = 0f
                qz = 0f
                qw = 1f
            }

            if (!hasReference) {
                refQx = qx
                refQy = qy
                refQz = qz
                refQw = qw
                hasReference = true
                onDeltaQuaternion(0f, 0f, 0f, 1f)
                return
            }

            // Delta quaternion = conj(ref) * cur.
            val ix = -refQx
            val iy = -refQy
            val iz = -refQz
            val iw = refQw
            val dx = iw * qx + ix * qw + iy * qz - iz * qy
            val dy = iw * qy - ix * qz + iy * qw + iz * qx
            val dz = iw * qz + ix * qy - iy * qx + iz * qw
            val dw = iw * qw - ix * qx - iy * qy - iz * qz
            onDeltaQuaternion(dx, dy, dz, dw)
        }

        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
    }

    private companion object {
        const val TAG = "AndroidHeadTracker"
    }
}
