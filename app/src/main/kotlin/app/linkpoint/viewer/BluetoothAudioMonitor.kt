package app.linkpoint.viewer

import android.content.Context
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Snapshot of Bluetooth audio output availability observed via [AudioManager.AudioDeviceCallback]. */
data class BluetoothAudioState(
    val connected: Boolean = false,
    val deviceLabel: String? = null,
)

/**
 * Observes Bluetooth audio output device connection and disconnection using
 * [AudioManager.AudioDeviceCallback] and [AudioManager.getDevices] (`GET_DEVICES_OUTPUTS`).
 *
 * Requires zero `BLUETOOTH_CONNECT` runtime permissions on Android 12+ (API 31+).
 */
class BluetoothAudioMonitor internal constructor(
    private val audioAccess: AudioAccess?,
    private val callbackHandler: Handler? = null,
) {
    constructor(context: Context?) : this(
        audioAccess = runCatching {
            context?.getSystemService(AudioManager::class.java)?.let(::SystemAudioAccess)
        }.getOrNull(),
        callbackHandler = runCatching { Handler(Looper.getMainLooper()) }.getOrNull(),
    )

    internal interface AudioAccess {
        fun getOutputDevices(): List<BluetoothAudioDeviceDescriptor>
        fun registerCallback(callback: AudioDeviceCallback, handler: Handler?)
        fun unregisterCallback(callback: AudioDeviceCallback)
    }

    internal data class BluetoothAudioDeviceDescriptor(
        val type: Int,
        val productName: String?,
        val isSink: Boolean = true,
    )

    private class SystemAudioAccess(
        private val audioManager: AudioManager,
    ) : AudioAccess {
        override fun getOutputDevices(): List<BluetoothAudioDeviceDescriptor> = audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).map { info ->
            BluetoothAudioDeviceDescriptor(
                type = info.type,
                productName = info.productName?.toString()?.trim()?.takeIf { it.isNotEmpty() },
                isSink = info.isSink,
            )
        }

        override fun registerCallback(callback: AudioDeviceCallback, handler: Handler?) {
            audioManager.registerAudioDeviceCallback(callback, handler)
        }

        override fun unregisterCallback(callback: AudioDeviceCallback) {
            audioManager.unregisterAudioDeviceCallback(callback)
        }
    }

    private val registrationLock = Any()

    @Volatile private var _isRegistered: Boolean = false

    private val _state = MutableStateFlow(BluetoothAudioState())
    val state: StateFlow<BluetoothAudioState> = _state.asStateFlow()

    val isRegistered: Boolean get() = _isRegistered

    internal val callback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) {
            refreshNow()
        }

        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) {
            refreshNow()
        }
    }

    fun start() {
        synchronized(registrationLock) {
            if (_isRegistered) return
            val access = audioAccess ?: return
            refreshNow()
            runCatching {
                access.registerCallback(callback, callbackHandler)
                _isRegistered = true
            }.onFailure { t ->
                val _ = runCatching { Log.w(TAG, "Unable to register AudioDeviceCallback", t) }
            }
        }
    }

    fun stop() {
        synchronized(registrationLock) {
            if (!_isRegistered) return
            _isRegistered = false
            val access = audioAccess ?: return
            runCatching {
                access.unregisterCallback(callback)
            }.onFailure { t ->
                val _ = runCatching { Log.w(TAG, "Unable to unregister AudioDeviceCallback", t) }
            }
        }
    }

    fun refreshNow() {
        val access = audioAccess ?: return
        val devices = runCatching { access.getOutputDevices() }.getOrElse { t ->
            val _ = runCatching { Log.w(TAG, "Failed to query audio output devices", t) }
            return
        }
        _state.value = resolveBluetoothAudioState(devices)
    }

    internal fun updateDevicesForTest(devices: List<BluetoothAudioDeviceDescriptor>) {
        _state.value = resolveBluetoothAudioState(devices)
    }

    companion object {
        private const val TAG = "BluetoothAudioMonitor"

        internal fun isBluetoothAudioDeviceType(type: Int): Boolean {
            if (type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                type == AudioDeviceInfo.TYPE_HEARING_AID
            ) {
                return true
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                if (type == AudioDeviceInfo.TYPE_BLE_HEADSET ||
                    type == AudioDeviceInfo.TYPE_BLE_SPEAKER
                ) {
                    return true
                }
            }
            return false
        }

        internal fun resolveBluetoothAudioState(
            devices: List<BluetoothAudioDeviceDescriptor>,
        ): BluetoothAudioState {
            val bluetoothOutput = devices.firstOrNull { device ->
                device.isSink && isBluetoothAudioDeviceType(device.type)
            }
            return if (bluetoothOutput != null) {
                BluetoothAudioState(
                    connected = true,
                    deviceLabel = bluetoothOutput.productName?.trim()?.takeIf { it.isNotEmpty() },
                )
            } else {
                BluetoothAudioState(connected = false, deviceLabel = null)
            }
        }
    }
}
