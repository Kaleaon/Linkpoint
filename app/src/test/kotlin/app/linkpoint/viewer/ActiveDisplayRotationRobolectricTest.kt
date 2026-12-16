package app.linkpoint.viewer

import android.content.Context
import android.content.ContextWrapper
import android.hardware.Sensor
import android.hardware.SensorManager
import android.hardware.display.DisplayManager
import android.view.Display
import android.view.Surface
import android.view.View
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.scene.Quat
import app.linkpoint.core.scene.Vec3
import app.linkpoint.viewer.world.GyroCameraController
import app.linkpoint.viewer.xr.HandheldGyroViewfinderController
import app.linkpoint.viewer.xr.OpenXrSessionManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.SensorEventBuilder
import org.robolectric.shadows.ShadowDisplayManager
import org.robolectric.shadows.ShadowSensor
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestLinkpointApp::class)
class ActiveDisplayRotationRobolectricTest {

    private class HostDisplayView(
        context: Context,
        var activeDisplay: Display?,
    ) : View(context) {
        override fun getDisplay(): Display? = activeDisplay
    }

    private fun degToRad(deg: Float): Float = (deg * PI / 180.0).toFloat()

    private fun addSecondaryDisplayWithRotation(
        context: Context,
        rotation: Int,
    ): Display {
        val displayManager = context.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
        val secondaryId = ShadowDisplayManager.addDisplay("w1920dp-h1080dp")
        val secondaryDisplay = requireNotNull(displayManager.getDisplay(secondaryId))
        shadowOf(secondaryDisplay).setRotation(rotation)
        return secondaryDisplay
    }

    private fun registerRotationSensor(context: Context): Sensor {
        val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
        val sensor = ShadowSensor.newInstance(Sensor.TYPE_GAME_ROTATION_VECTOR)
        shadowOf(sensorManager).addSensor(sensor)
        return sensor
    }

    @Test
    fun `resolveActiveDisplayRotation prioritizes host view then visual context then default display then rotation 0`() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val displayManager = app.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
        val defaultDisplay = requireNotNull(displayManager.getDisplay(Display.DEFAULT_DISPLAY))
        shadowOf(defaultDisplay).setRotation(Surface.ROTATION_0)

        val secondaryDisplay = addSecondaryDisplayWithRotation(app, Surface.ROTATION_90)
        val tertiaryDisplay = addSecondaryDisplayWithRotation(app, Surface.ROTATION_270)
        val visualContext = app.createDisplayContext(secondaryDisplay)
        val hostView = HostDisplayView(app, tertiaryDisplay)

        // 1. Attached hostView display wins over both visualContext and DEFAULT_DISPLAY.
        assertEquals(Surface.ROTATION_270, resolveActiveDisplayRotation(visualContext, hostView))
        assertEquals(Surface.ROTATION_270, resolveActiveDisplayRotation(app, hostView))

        // 2. Detached hostView (display == null) falls back to visual context.display on API 30+.
        hostView.activeDisplay = null
        assertEquals(Surface.ROTATION_90, resolveActiveDisplayRotation(visualContext, hostView))

        // 3. Non-visual Application context with null hostView display does not throw and falls back to DEFAULT_DISPLAY.
        shadowOf(defaultDisplay).setRotation(Surface.ROTATION_180)
        assertEquals(Surface.ROTATION_180, resolveActiveDisplayRotation(app, hostView))
        assertEquals(Surface.ROTATION_180, resolveActiveDisplayRotation(app))

        // 4. Missing DisplayManager falls back cleanly to Surface.ROTATION_0.
        val noDisplayServiceContext = object : ContextWrapper(app) {
            override fun getSystemService(name: String): Any? = if (name == Context.DISPLAY_SERVICE) null else super.getSystemService(name)
        }
        assertEquals(Surface.ROTATION_0, resolveActiveDisplayRotation(noDisplayServiceContext, hostView))
    }

    @Test
    fun `openXrSessionManager remaps head pose using host view secondary display rotations and falls back safely`() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val _ = registerRotationSensor(app)
        val displayManager = app.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
        val defaultDisplay = requireNotNull(displayManager.getDisplay(Display.DEFAULT_DISPLAY))
        shadowOf(defaultDisplay).setRotation(Surface.ROTATION_0)

        val devXRot = Quat.fromAxisAngle(Vec3(1f, 0f, 0f), degToRad(25f))

        data class RotationCase(val rotation: Int, val expectedYawDeg: Float, val expectedPitchDeg: Float)
        val cases = listOf(
            RotationCase(Surface.ROTATION_90, expectedYawDeg = 25f, expectedPitchDeg = 0f),
            RotationCase(Surface.ROTATION_180, expectedYawDeg = 0f, expectedPitchDeg = -25f),
            RotationCase(Surface.ROTATION_270, expectedYawDeg = -25f, expectedPitchDeg = 0f),
        )

        for (case in cases) {
            val secondaryDisplay = addSecondaryDisplayWithRotation(app, case.rotation)
            val hostView = HostDisplayView(app, secondaryDisplay)
            val manager = OpenXrSessionManager(
                context = app,
                displayRotationProvider = { resolveActiveDisplayRotation(app, hostView) },
            )
            manager.startTracking()
            manager.handleRawQuaternion(Quat.IDENTITY)
            manager.handleRawQuaternion(devXRot)

            assertEquals("OpenXR yaw for rotation=${case.rotation}", case.expectedYawDeg, manager.status.value.headYawDeg, 1e-2f)
            assertEquals("OpenXR pitch for rotation=${case.rotation}", case.expectedPitchDeg, manager.status.value.headPitchDeg, 1e-2f)

            // Detaching hostView falls back to DEFAULT_DISPLAY (ROTATION_0) without throwing.
            hostView.activeDisplay = null
            manager.handleRawQuaternion(devXRot)
            assertEquals("Fallback yaw after detach", 0f, manager.status.value.headYawDeg, 1e-2f)
            assertEquals("Fallback pitch after detach", 25f, manager.status.value.headPitchDeg, 1e-2f)
            manager.stopTracking()
        }

        // Single-argument constructor with non-visual Application context works without throwing.
        val appManager = OpenXrSessionManager(app)
        appManager.startTracking()
        appManager.handleRawQuaternion(Quat.IDENTITY)
        appManager.handleRawQuaternion(devXRot)
        assertEquals(0f, appManager.status.value.headYawDeg, 1e-2f)
        assertEquals(25f, appManager.status.value.headPitchDeg, 1e-2f)
        appManager.stopTracking()

        // Single-argument constructor with visual display context uses that display's rotation.
        val secondaryDisplay = addSecondaryDisplayWithRotation(app, Surface.ROTATION_90)
        val visualManager = OpenXrSessionManager(app.createDisplayContext(secondaryDisplay))
        visualManager.startTracking()
        visualManager.handleRawQuaternion(Quat.IDENTITY)
        visualManager.handleRawQuaternion(devXRot)
        assertEquals(25f, visualManager.status.value.headYawDeg, 1e-2f)
        assertEquals(0f, visualManager.status.value.headPitchDeg, 1e-2f)
        visualManager.stopTracking()
    }

    @Test
    fun `handheldGyroViewfinderController remaps framing using host view secondary display rotations and falls back safely`() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val _ = registerRotationSensor(app)
        val displayManager = app.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
        val defaultDisplay = requireNotNull(displayManager.getDisplay(Display.DEFAULT_DISPLAY))
        shadowOf(defaultDisplay).setRotation(Surface.ROTATION_0)

        val devXRot = Quat.fromAxisAngle(Vec3(1f, 0f, 0f), degToRad(25f))

        data class RotationCase(val rotation: Int, val expectedYawRad: Float, val expectedPitchRad: Float)
        val cases = listOf(
            RotationCase(Surface.ROTATION_90, expectedYawRad = degToRad(25f), expectedPitchRad = 0f),
            RotationCase(Surface.ROTATION_180, expectedYawRad = 0f, expectedPitchRad = degToRad(-25f)),
            RotationCase(Surface.ROTATION_270, expectedYawRad = degToRad(-25f), expectedPitchRad = 0f),
        )

        for (case in cases) {
            val secondaryDisplay = addSecondaryDisplayWithRotation(app, case.rotation)
            val hostView = HostDisplayView(app, secondaryDisplay)
            val controller = HandheldGyroViewfinderController(
                context = app,
                displayRotationProvider = { resolveActiveDisplayRotation(app, hostView) },
                smoothingAlpha = 1.0f,
            )
            controller.setEnabled(true)
            controller.syncTracking(true)
            val _ = controller.processRawQuaternion(Quat.IDENTITY)
            val delta = requireNotNull(controller.processRawQuaternion(devXRot))

            assertEquals("Viewfinder yaw for rotation=${case.rotation}", case.expectedYawRad, delta.deltaYawRad, 1e-3f)
            assertEquals("Viewfinder pitch for rotation=${case.rotation}", case.expectedPitchRad, delta.deltaPitchRad, 1e-3f)

            // Detaching hostView falls back to DEFAULT_DISPLAY (ROTATION_0) without throwing.
            hostView.activeDisplay = null
            val fallbackDelta = requireNotNull(controller.processRawQuaternion(devXRot))
            assertEquals("Fallback yaw after detach", 0f, fallbackDelta.deltaYawRad, 1e-3f)
            assertEquals("Fallback pitch after detach", degToRad(25f), fallbackDelta.deltaPitchRad, 1e-3f)
            controller.stopTracking()
        }

        // Single-argument constructor with non-visual Application context works without throwing.
        val appController = HandheldGyroViewfinderController(app)
        appController.smoothingAlpha = 1.0f
        appController.setEnabled(true)
        appController.syncTracking(true)
        val _ = appController.processRawQuaternion(Quat.IDENTITY)
        val appDelta = requireNotNull(appController.processRawQuaternion(devXRot))
        assertEquals(0f, appDelta.deltaYawRad, 1e-3f)
        assertEquals(degToRad(25f), appDelta.deltaPitchRad, 1e-3f)
        appController.stopTracking()

        // Single-argument constructor with visual display context uses that display's rotation.
        val secondaryDisplay = addSecondaryDisplayWithRotation(app, Surface.ROTATION_270)
        val visualController = HandheldGyroViewfinderController(app.createDisplayContext(secondaryDisplay))
        visualController.smoothingAlpha = 1.0f
        visualController.setEnabled(true)
        visualController.syncTracking(true)
        val _ = visualController.processRawQuaternion(Quat.IDENTITY)
        val visualDelta = requireNotNull(visualController.processRawQuaternion(devXRot))
        assertEquals(degToRad(-25f), visualDelta.deltaYawRad, 1e-3f)
        assertEquals(0f, visualDelta.deltaPitchRad, 1e-3f)
        visualController.stopTracking()
    }

    @Test
    fun `gyroCameraController remaps sensor events using host view secondary display rotations and falls back safely`() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val sensor = registerRotationSensor(app)
        val displayManager = app.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
        val defaultDisplay = requireNotNull(displayManager.getDisplay(Display.DEFAULT_DISPLAY))
        shadowOf(defaultDisplay).setRotation(Surface.ROTATION_0)

        val secondaryRotations = listOf(
            Surface.ROTATION_90,
            Surface.ROTATION_180,
            Surface.ROTATION_270,
        )

        for (rotation in secondaryRotations) {
            val secondaryDisplay = addSecondaryDisplayWithRotation(app, rotation)
            val hostView = HostDisplayView(app, secondaryDisplay)
            val deltas = mutableListOf<Pair<Float, Float>>()
            val controller = GyroCameraController(
                context = app,
                displayRotationProvider = { resolveActiveDisplayRotation(app, hostView) },
            )
            controller.onGyroDelta = { dy, dp -> deltas += dy to dp }
            controller.startTracking()

            // Feed neutral upright pose and then pan-left + tilt-up pose in the secondary display's frame.
            controller.onSensorChanged(buildRotationVectorEvent(sensor, 0f, 0f, rotation))
            assertTrue("Initial baseline sample should not emit delta for rotation=$rotation", deltas.isEmpty())

            controller.onSensorChanged(buildRotationVectorEvent(sensor, yawOffsetRad = 0.20f, pitchRad = 0.18f, displayRotation = rotation))
            assertEquals("Expected one delta emission for rotation=$rotation", 1, deltas.size)
            val (dy, dp) = deltas.single()
            assertTrue("Panning left on secondary display rotation=$rotation must produce positive yaw (was $dy)", dy > 0.05f)
            assertTrue("Tilting up on secondary display rotation=$rotation must produce positive pitch (was $dp)", dp > 0.04f)

            // Detaching hostView falls back to DEFAULT_DISPLAY (ROTATION_0) and re-baselines cleanly without throwing.
            hostView.activeDisplay = null
            deltas.clear()
            controller.onSensorChanged(buildRotationVectorEvent(sensor, 0f, 0f, Surface.ROTATION_0))
            assertTrue("Re-baseline on detach fallback must not spike", deltas.isEmpty())
            controller.onSensorChanged(buildRotationVectorEvent(sensor, 0.20f, 0.18f, Surface.ROTATION_0))
            assertEquals(1, deltas.size)
            assertTrue(deltas.single().first > 0.05f)
            assertTrue(deltas.single().second > 0.04f)
            controller.stopTracking()
        }

        // Single-argument constructor with non-visual Application context works without throwing.
        val appDeltas = mutableListOf<Pair<Float, Float>>()
        val appController = GyroCameraController(app)
        appController.onGyroDelta = { dy, dp -> appDeltas += dy to dp }
        appController.startTracking()
        appController.onSensorChanged(buildRotationVectorEvent(sensor, 0f, 0f, Surface.ROTATION_0))
        appController.onSensorChanged(buildRotationVectorEvent(sensor, 0.20f, 0.18f, Surface.ROTATION_0))
        assertEquals(1, appDeltas.size)
        assertTrue(appDeltas.single().first > 0.05f)
        assertTrue(appDeltas.single().second > 0.04f)
        appController.stopTracking()

        // Single-argument constructor with visual display context uses that display's rotation.
        val secondaryDisplay = addSecondaryDisplayWithRotation(app, Surface.ROTATION_90)
        val visualDeltas = mutableListOf<Pair<Float, Float>>()
        val visualController = GyroCameraController(app.createDisplayContext(secondaryDisplay))
        visualController.onGyroDelta = { dy, dp -> visualDeltas += dy to dp }
        visualController.startTracking()
        visualController.onSensorChanged(buildRotationVectorEvent(sensor, 0f, 0f, Surface.ROTATION_90))
        visualController.onSensorChanged(buildRotationVectorEvent(sensor, 0.20f, 0.18f, Surface.ROTATION_90))
        assertEquals(1, visualDeltas.size)
        assertTrue(visualDeltas.single().first > 0.05f)
        assertTrue(visualDeltas.single().second > 0.04f)
        visualController.stopTracking()
    }

    private fun buildRotationVectorEvent(
        sensor: Sensor,
        yawOffsetRad: Float,
        pitchRad: Float,
        displayRotation: Int,
    ) = SensorEventBuilder.newBuilder()
        .setSensor(sensor)
        .setValues(buildRotationVectorValues(yawOffsetRad, pitchRad, displayRotation))
        .build()

    private fun buildRotationVectorValues(
        yawOffsetRad: Float,
        pitchRad: Float,
        displayRotation: Int,
    ): FloatArray {
        val yaw = (PI / 2.0).toFloat() + yawOffsetRad
        val cy = cos(yaw)
        val sy = sin(yaw)
        val cp = cos(pitchRad)
        val sp = sin(pitchRad)

        val fwdX = cy * cp
        val fwdY = sy * cp
        val fwdZ = sp

        val rightX = sy
        val rightY = -cy
        val rightZ = 0f

        val outX = -fwdX
        val outY = -fwdY
        val outZ = -fwdZ

        val upX = outY * rightZ - outZ * rightY
        val upY = outZ * rightX - outX * rightZ
        val upZ = outX * rightY - outY * rightX

        val (devX, devY) = when (displayRotation) {
            Surface.ROTATION_90 -> floatArrayOf(upX, upY, upZ) to floatArrayOf(-rightX, -rightY, -rightZ)
            Surface.ROTATION_180 -> floatArrayOf(-rightX, -rightY, -rightZ) to floatArrayOf(-upX, -upY, -upZ)
            Surface.ROTATION_270 -> floatArrayOf(-upX, -upY, -upZ) to floatArrayOf(rightX, rightY, rightZ)
            else -> floatArrayOf(rightX, rightY, rightZ) to floatArrayOf(upX, upY, upZ)
        }
        val devZ = floatArrayOf(outX, outY, outZ)

        val matrix = floatArrayOf(
            devX[0], devY[0], devZ[0],
            devX[1], devY[1], devZ[1],
            devX[2], devY[2], devZ[2],
        )
        val q = GyroCameraController.matrixToQuat(matrix)
        return if (q.w >= 0f) {
            floatArrayOf(q.x, q.y, q.z, q.w)
        } else {
            floatArrayOf(-q.x, -q.y, -q.z, -q.w)
        }
    }
}
