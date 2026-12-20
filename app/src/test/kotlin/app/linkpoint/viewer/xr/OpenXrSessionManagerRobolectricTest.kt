package app.linkpoint.viewer.xr

import android.content.ComponentName
import android.content.Context
import android.content.IntentFilter
import android.content.pm.PackageInfo
import android.content.pm.ServiceInfo
import android.hardware.Sensor
import android.hardware.SensorManager
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.viewer.TestLinkpointApp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.SensorBuilder

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestLinkpointApp::class)
class OpenXrSessionManagerRobolectricTest {

    @Test
    fun `falls back to Stereo Side-by-Side when no OpenXR runtime or rotation sensor exists`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val status = OpenXrSessionManager(context).status.value

        assertFalse(status.openXrDetected)
        assertFalse(status.hasRotationSensor)
        assertFalse(status.trackingActive)
        assertEquals("Stereo Side-by-Side", status.runtimeName)
    }

    @Test
    fun `falls back to Stereo + Hardware IMU when rotation sensor is present without OpenXR runtime`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
        shadowOf(sensorManager).addSensor(SensorBuilder.newBuilder().setType(Sensor.TYPE_GAME_ROTATION_VECTOR).build())

        val status = OpenXrSessionManager(context).status.value

        assertFalse(status.openXrDetected)
        assertTrue(status.hasRotationSensor)
        assertEquals("Stereo + Hardware IMU", status.runtimeName)
    }

    @Test
    fun `detects OpenXR runtime advertised by OpenXRRuntimeService intent`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val shadowPm = shadowOf(context.packageManager)
        val serviceInfo = ServiceInfo().apply {
            packageName = "com.meta.xr.runtime"
            name = "com.meta.xr.runtime.OpenXrService"
        }
        shadowPm.addOrUpdateService(serviceInfo)
        shadowPm.addIntentFilterForService(
            ComponentName(serviceInfo.packageName, serviceInfo.name),
            IntentFilter("org.khronos.openxr.OpenXRRuntimeService"),
        )

        val status = OpenXrSessionManager(context).status.value

        assertTrue(status.openXrDetected)
        assertEquals("Meta OpenXR Runtime", status.runtimeName)
    }

    @Test
    fun `detects generic OpenXR runtime package via intent service`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val shadowPm = shadowOf(context.packageManager)
        val serviceInfo = ServiceInfo().apply {
            packageName = "com.example.custom.xr"
            name = "com.example.custom.xr.Service"
        }
        shadowPm.addOrUpdateService(serviceInfo)
        shadowPm.addIntentFilterForService(
            ComponentName(serviceInfo.packageName, serviceInfo.name),
            IntentFilter("org.khronos.openxr.OpenXRRuntimeService"),
        )

        val status = OpenXrSessionManager(context).status.value

        assertTrue(status.openXrDetected)
        assertEquals("OpenXR (com.example.custom.xr)", status.runtimeName)
    }

    @Test
    fun `falls back to known OpenXR package lookup when intent query returns empty`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val shadowPm = shadowOf(context.packageManager)
        val xrPkg = PackageInfo().apply {
            packageName = "com.google.android.xr.runtime"
        }
        shadowPm.installPackage(xrPkg)

        val status = OpenXrSessionManager(context).status.value

        assertTrue(status.openXrDetected)
        assertEquals("Android XR OpenXR Runtime", status.runtimeName)
    }
}
