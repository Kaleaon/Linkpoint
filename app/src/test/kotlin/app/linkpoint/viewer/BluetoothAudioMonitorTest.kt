package app.linkpoint.viewer

import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.os.Handler
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BluetoothAudioMonitorTest {

    private class FakeAudioAccess(
        var devices: List<BluetoothAudioMonitor.BluetoothAudioDeviceDescriptor> = emptyList(),
    ) : BluetoothAudioMonitor.AudioAccess {
        var registeredCallback: AudioDeviceCallback? = null
        var unregisterCount: Int = 0

        override fun getOutputDevices(): List<BluetoothAudioMonitor.BluetoothAudioDeviceDescriptor> = devices

        override fun registerCallback(callback: AudioDeviceCallback, handler: Handler?) {
            registeredCallback = callback
        }

        override fun unregisterCallback(callback: AudioDeviceCallback) {
            unregisterCount += 1
            if (registeredCallback === callback) {
                registeredCallback = null
            }
        }
    }

    @Test
    fun detectsBluetoothAudioConnectAndDisconnectViaAudioDeviceCallback() {
        val access = FakeAudioAccess(
            devices = listOf(
                BluetoothAudioMonitor.BluetoothAudioDeviceDescriptor(
                    type = AudioDeviceInfo.TYPE_BUILTIN_SPEAKER,
                    productName = "Phone Speaker",
                    isSink = true,
                ),
            ),
        )
        val monitor = BluetoothAudioMonitor(audioAccess = access, callbackHandler = null)

        monitor.start()
        assertTrue(monitor.isRegistered)
        assertFalse(monitor.state.value.connected)
        assertNull(monitor.state.value.deviceLabel)

        // Simulate Bluetooth A2DP headphones added.
        access.devices = listOf(
            BluetoothAudioMonitor.BluetoothAudioDeviceDescriptor(
                type = AudioDeviceInfo.TYPE_BUILTIN_SPEAKER,
                productName = "Phone Speaker",
                isSink = true,
            ),
            BluetoothAudioMonitor.BluetoothAudioDeviceDescriptor(
                type = AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
                productName = "Pixel Buds Pro",
                isSink = true,
            ),
        )
        access.registeredCallback!!.onAudioDevicesAdded(null)
        assertTrue(monitor.state.value.connected)
        assertEquals("Pixel Buds Pro", monitor.state.value.deviceLabel)

        // Simulate Bluetooth headphones removed.
        access.devices = listOf(
            BluetoothAudioMonitor.BluetoothAudioDeviceDescriptor(
                type = AudioDeviceInfo.TYPE_BUILTIN_SPEAKER,
                productName = "Phone Speaker",
                isSink = true,
            ),
        )
        access.registeredCallback!!.onAudioDevicesRemoved(null)
        assertFalse(monitor.state.value.connected)
        assertNull(monitor.state.value.deviceLabel)

        monitor.stop()
        assertFalse(monitor.isRegistered)
        assertEquals(1, access.unregisterCount)
    }

    @Test
    fun ignoresNonSinkBluetoothSources() {
        val resolved = BluetoothAudioMonitor.resolveBluetoothAudioState(
            listOf(
                BluetoothAudioMonitor.BluetoothAudioDeviceDescriptor(
                    type = AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
                    productName = "BT Mic Only",
                    isSink = false,
                ),
            ),
        )
        assertFalse(resolved.connected)
        assertNull(resolved.deviceLabel)
    }
}
