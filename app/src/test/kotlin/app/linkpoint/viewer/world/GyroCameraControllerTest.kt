package app.linkpoint.viewer.world

import android.view.Surface
import app.linkpoint.core.scene.CameraMode
import app.linkpoint.core.scene.CameraRig
import app.linkpoint.core.scene.Quat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

class GyroCameraControllerTest {

    @Test
    fun displayRotationRemappingProducesConsistentYawAndPitchAcrossAllOrientations() {
        val rotations = listOf(
            Surface.ROTATION_0,
            Surface.ROTATION_90,
            Surface.ROTATION_180,
            Surface.ROTATION_270,
        )

        val baselineYaw = (PI / 2.0).toFloat() // Facing North (+Y)
        val panLeftRad = 0.20f
        val tiltUpRad = 0.18f

        for (rotation in rotations) {
            val deltas = mutableListOf<Pair<Float, Float>>()
            var currentRotation = rotation
            val controller = createTestController(
                displayRotation = { currentRotation },
            )
            controller.onGyroDelta = { dy, dp -> deltas += dy to dp }
            controller.startTracking()

            // Initial neutral upright pose facing North (+Y)
            controller.processRotationMatrix(
                buildDeviceMatrixForDisplayRotation(yawOffsetRad = 0f, pitchRad = 0f, displayRotation = rotation),
                rotation,
            )
            assertTrue("Initial baseline sample should not emit a delta for rotation=$rotation", deltas.isEmpty())

            // Pan left (CCW around +Z) and tilt up (+pitch)
            controller.processRotationMatrix(
                buildDeviceMatrixForDisplayRotation(yawOffsetRad = panLeftRad, pitchRad = tiltUpRad, displayRotation = rotation),
                rotation,
            )
            assertEquals("Expected one delta emission for rotation=$rotation", 1, deltas.size)
            val (dy, dp) = deltas.single()
            assertTrue("Panning left must produce positive deltaYaw in rotation=$rotation (was $dy)", dy > 0.05f)
            assertTrue("Tilting upward must produce positive deltaPitch in rotation=$rotation (was $dp)", dp > 0.04f)

            // Verify raw extracted yaw/pitch match world ENU expectations
            val remapped = FloatArray(9)
            val (ax, ay) = GyroCameraController.axesForDisplayRotation(rotation)
            assertTrue(
                GyroCameraController.remapMatrixSoftware(
                    buildDeviceMatrixForDisplayRotation(yawOffsetRad = panLeftRad, pitchRad = tiltUpRad, displayRotation = rotation),
                    ax,
                    ay,
                    remapped,
                ),
            )
            val sample = GyroCameraController.extractYawPitch(remapped)
            assertEquals("Yaw in rotation=$rotation", baselineYaw + panLeftRad, sample.yawRad, 1e-4f)
            assertEquals("Pitch in rotation=$rotation", tiltUpRad, sample.pitchRad, 1e-4f)
        }
    }

    @Test
    fun tremorDeadzoneSuppressesMicroJitterAndRecenterZeroesReferenceQuaternion() {
        val deltas = mutableListOf<Pair<Float, Float>>()
        val controller = createTestController(displayRotation = { Surface.ROTATION_0 })
        controller.onGyroDelta = { dy, dp -> deltas += dy to dp }
        controller.startTracking()

        // Baseline
        controller.processRotationMatrix(
            buildDeviceMatrixForDisplayRotation(0f, 0f, Surface.ROTATION_0),
            Surface.ROTATION_0,
        )

        // Sub-deadzone micro-tremor (0.0005 rad < DEADZONE_RAD)
        controller.processRotationMatrix(
            buildDeviceMatrixForDisplayRotation(0.0005f, -0.0005f, Surface.ROTATION_0),
            Surface.ROTATION_0,
        )
        assertTrue("Sub-deadzone tremor must be suppressed", deltas.isEmpty())

        // Intentional turn moves relativeOrientation away from identity
        controller.processRotationMatrix(
            buildDeviceMatrixForDisplayRotation(0.30f, 0.15f, Surface.ROTATION_0),
            Surface.ROTATION_0,
        )
        assertEquals(1, deltas.size)
        assertTrue("Relative orientation should reflect movement before recenter", abs(controller.relativeOrientation.w) < 0.999f)

        // Recenter zeroes reference quaternion immediately and suppresses next-sample jump
        controller.recenter()
        assertEquals(Quat.IDENTITY.x, controller.relativeOrientation.x, 1e-5f)
        assertEquals(Quat.IDENTITY.y, controller.relativeOrientation.y, 1e-5f)
        assertEquals(Quat.IDENTITY.z, controller.relativeOrientation.z, 1e-5f)
        assertEquals(Quat.IDENTITY.w, controller.relativeOrientation.w, 1e-5f)

        val countAfterRecenter = deltas.size
        controller.processRotationMatrix(
            buildDeviceMatrixForDisplayRotation(0.30f, 0.15f, Surface.ROTATION_0),
            Surface.ROTATION_0,
        )
        assertEquals("Re-baselining sample after recenter must not emit a jump", countAfterRecenter, deltas.size)
    }

    @Test
    fun recenterInvokesOnRecenterCallbackAfterClearingRelativeOrientation() {
        val controller = createTestController(displayRotation = { Surface.ROTATION_0 })
        val rig = CameraRig().apply {
            selectMode(CameraMode.ORBIT)
            distance = 9.5f
            fovDegrees = 68f
            yaw = 0.6f
            pitch = CameraRig.DEFAULT_PITCH
            lockedYawOffset = 0f
        }
        controller.onGyroDelta = { dy, dp -> rig.applyGyroDelta(dy, dp) }
        controller.startTracking()

        // Feed baseline and a turned pose so relativeOrientation != IDENTITY and CameraRig accumulates drift
        controller.processRotationMatrix(
            buildDeviceMatrixForDisplayRotation(0f, 0f, Surface.ROTATION_0),
            Surface.ROTATION_0,
        )
        controller.processRotationMatrix(
            buildDeviceMatrixForDisplayRotation(0.35f, 0.20f, Surface.ROTATION_0),
            Surface.ROTATION_0,
        )
        assertTrue("Relative orientation should move away from identity before recenter", abs(controller.relativeOrientation.w) < 0.999f)
        assertTrue("CameraRig yaw should drift before recenter", abs(rig.yaw - 0.6f) > 0.05f)

        var recenterCalls = 0
        var relativeAtCallback: Quat? = null
        controller.onRecenter = {
            recenterCalls++
            relativeAtCallback = controller.relativeOrientation
            rig.recenterGyro(avatarYaw = 0.6f)
        }

        controller.recenter()

        assertEquals("recenter() must invoke onRecenter once", 1, recenterCalls)
        val observedRelative = requireNotNull(relativeAtCallback)
        assertEquals(Quat.IDENTITY.x, observedRelative.x, 1e-5f)
        assertEquals(Quat.IDENTITY.y, observedRelative.y, 1e-5f)
        assertEquals(Quat.IDENTITY.z, observedRelative.z, 1e-5f)
        assertEquals(Quat.IDENTITY.w, observedRelative.w, 1e-5f)
        assertEquals(0.6f, rig.yaw, 1e-5f)
        assertEquals(0f, rig.lockedYawOffset, 1e-6f)
        assertEquals(CameraRig.DEFAULT_PITCH, rig.pitch, 1e-5f)
        assertEquals(9.5f, rig.distance, 1e-5f)
        assertEquals(68f, rig.fovDegrees, 1e-5f)

        // Calling recenter() with no callback wired must remain a safe no-op
        controller.onRecenter = null
        controller.recenter()
        assertEquals(1, recenterCalls)
    }

    @Test
    fun displayRotationChangeRebaselinesWithoutSpuriousJump() {
        val deltas = mutableListOf<Pair<Float, Float>>()
        val controller = createTestController(displayRotation = { Surface.ROTATION_0 })
        controller.onGyroDelta = { dy, dp -> deltas += dy to dp }
        controller.startTracking()

        controller.processRotationMatrix(
            buildDeviceMatrixForDisplayRotation(0f, 0f, Surface.ROTATION_0),
            Surface.ROTATION_0,
        )
        // Rotate screen to landscape ROTATION_90 at a different yaw — must re-baseline instead of jumping
        controller.processRotationMatrix(
            buildDeviceMatrixForDisplayRotation(0.5f, 0.2f, Surface.ROTATION_90),
            Surface.ROTATION_90,
        )
        assertTrue("Display rotation change must re-baseline cleanly with no delta spike", deltas.isEmpty())
    }

    @Test
    fun lifecyclePreventsDuplicateRegistrationAndUnregistersCleanly() {
        var registerCalls = 0
        var unregisterCalls = 0
        val controller = GyroCameraController(
            hasSensor = true,
            registerSensor = {
                registerCalls++
                true
            },
            unregisterSensor = { unregisterCalls++ },
            displayRotationProvider = { Surface.ROTATION_0 },
            remapCoordinateSystem = GyroCameraController::remapMatrixSoftware,
        )

        assertTrue(controller.hasRotationSensor)
        assertFalse(controller.isTracking)

        controller.startTracking()
        controller.startTracking() // Idempotent guard
        assertEquals("startTracking must not register duplicate listeners", 1, registerCalls)
        assertTrue(controller.isTracking)

        controller.stopTracking()
        controller.stopTracking() // Idempotent guard
        assertEquals("stopTracking must unregister listener exactly once", 1, unregisterCalls)
        assertFalse(controller.isTracking)
    }

    @Test
    fun missingRotationSensorNeverRegistersListener() {
        var registerCalls = 0
        val controller = GyroCameraController(
            hasSensor = false,
            registerSensor = {
                registerCalls++
                true
            },
            unregisterSensor = {},
            displayRotationProvider = { Surface.ROTATION_0 },
            remapCoordinateSystem = GyroCameraController::remapMatrixSoftware,
        )

        assertFalse(controller.hasRotationSensor)
        controller.startTracking()
        assertFalse(controller.isTracking)
        assertEquals(0, registerCalls)
    }

    @Test
    fun prefsDefaultAndWorldScreenStereoGatingGuardrailsHold() {
        val prefsSrc = appSource("app/linkpoint/viewer/data/Prefs.kt")
        assertTrue(
            "handheldGyroEnabled must default to false in Prefs",
            prefsSrc.contains("getBoolean(\"handheld_gyro_enabled\", false)"),
        )

        val worldSrc = appSource("app/linkpoint/viewer/ui/WorldScreen.kt")
        assertTrue(
            "WorldScreen must gate GyroCameraController behind isActive && handheldGyroEnabled && !stereoEnabled",
            worldSrc.contains("isActive && handheldGyroEnabled && !stereoEnabled"),
        )
        assertTrue(
            "WorldScreen must expose world_gyro_recenter_chip in the HUD bar",
            worldSrc.contains("world_gyro_recenter_chip"),
        )

        val quickPrefsSrc = appSource("app/linkpoint/viewer/ui/QuickPrefsDrawer.kt")
        assertTrue(
            "QuickPrefsDrawer must expose quick_prefs_gyro_look switch",
            quickPrefsSrc.contains("quick_prefs_gyro_look"),
        )
        assertTrue(
            "QuickPrefsDrawer must expose quick_prefs_gyro_recenter chip",
            quickPrefsSrc.contains("quick_prefs_gyro_recenter"),
        )
    }

    @Test
    fun worldScreenSuspendsHandheldGyroDuringViewfinderLockPipAnd360Capture() {
        val worldSrc = appSource("app/linkpoint/viewer/ui/WorldScreen.kt")
        val gateStart = worldSrc.indexOf("val phototoolsGyroViewfinderActive")
        assertTrue("WorldScreen must compute phototoolsGyroViewfinderActive", gateStart >= 0)
        val effectEnd = worldSrc.indexOf("LaunchedEffect(isInPip, syncWorldRenderState)", startIndex = gateStart)
        assertTrue("WorldScreen must keep handheld gyro DisposableEffect near viewfinder setup", effectEnd > gateStart)
        val gateSection = worldSrc.substring(gateStart, effectEnd)

        assertTrue(
            "phototoolsGyroViewfinderActive must check ActiveWorldTool.PHOTOTOOLS and gyroViewfinderState.enabled",
            gateSection.contains("activeTool == ActiveWorldTool.PHOTOTOOLS") &&
                gateSection.contains("gyroViewfinderState.enabled"),
        )
        assertFalse(
            "phototoolsGyroViewfinderActive must stay active when framing is locked",
            gateSection.contains("gyroViewfinderState.locked"),
        )
        assertTrue(
            "WorldScreen must suspend handheld gyro during Phototools viewfinder, PiP, and 360 capture",
            gateSection.contains("!phototoolsGyroViewfinderActive") &&
                gateSection.contains("!isInPip") &&
                gateSection.contains("!capturing360"),
        )
        assertTrue(
            "WorldScreen DisposableEffect must key on shouldTrackHandheldGyro to stop and resume tracking cleanly",
            gateSection.contains("DisposableEffect(gyroController, renderer, owner, shouldTrackHandheldGyro)"),
        )
        assertTrue(
            "WorldScreen DisposableEffect must wire gyroController.onRecenter to CameraRig.recenterGyro and clear it onDispose",
            "gyroController.onRecenter = {" in gateSection &&
                "renderer.cameraRig.recenterGyro(host.session.bodyYawRadians)" in gateSection &&
                "gyroController.onRecenter = null" in gateSection,
        )
    }

    private fun createTestController(displayRotation: () -> Int): GyroCameraController = GyroCameraController(
        hasSensor = true,
        registerSensor = { true },
        unregisterSensor = {},
        displayRotationProvider = displayRotation,
        remapCoordinateSystem = GyroCameraController::remapMatrixSoftware,
    )

    /**
     * Build a physical-device-to-world ENU 3x3 rotation matrix representing a phone held upright
     * in [displayRotation], facing North (+Y) rotated CCW by [yawOffsetRad] and pitched upward
     * by [pitchRad].
     */
    private fun buildDeviceMatrixForDisplayRotation(
        yawOffsetRad: Float,
        pitchRad: Float,
        displayRotation: Int,
    ): FloatArray {
        val yaw = (PI / 2.0).toFloat() + yawOffsetRad
        val cy = cos(yaw)
        val sy = sin(yaw)
        val cp = cos(pitchRad)
        val sp = sin(pitchRad)

        // Screen-space basis in world ENU:
        // fwd = (cos(yaw)*cos(pitch), sin(yaw)*cos(pitch), sin(pitch))
        // screenOut (+Z) = -fwd
        // screenRight (+X) = fwd x WorldUp(0,0,1) normalized = (sin(yaw), -cos(yaw), 0)
        // screenUp (+Y) = screenOut x screenRight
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

        // Convert screen-frame columns back to physical device-frame columns for the given displayRotation.
        // Recall:
        // ROTATION_0:   devX = +screenX, devY = +screenY, devZ = +screenZ
        // ROTATION_90:  devX = +screenY, devY = -screenX, devZ = +screenZ
        // ROTATION_180: devX = -screenX, devY = -screenY, devZ = +screenZ
        // ROTATION_270: devX = -screenY, devY = +screenX, devZ = +screenZ
        val (devX, devY) = when (displayRotation) {
            Surface.ROTATION_90 -> floatArrayOf(upX, upY, upZ) to floatArrayOf(-rightX, -rightY, -rightZ)
            Surface.ROTATION_180 -> floatArrayOf(-rightX, -rightY, -rightZ) to floatArrayOf(-upX, -upY, -upZ)
            Surface.ROTATION_270 -> floatArrayOf(-upX, -upY, -upZ) to floatArrayOf(rightX, rightY, rightZ)
            else -> floatArrayOf(rightX, rightY, rightZ) to floatArrayOf(upX, upY, upZ)
        }
        val devZ = floatArrayOf(outX, outY, outZ)

        return floatArrayOf(
            devX[0], devY[0], devZ[0],
            devX[1], devY[1], devZ[1],
            devX[2], devY[2], devZ[2],
        )
    }

    private fun appSource(relativePath: String): String {
        val candidates = listOf(
            File("src/main/kotlin/$relativePath"),
            File("app/src/main/kotlin/$relativePath"),
        )
        return candidates.first { it.exists() }.readText()
    }
}
