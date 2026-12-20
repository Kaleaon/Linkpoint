package app.linkpoint.viewer.ui

import android.view.Surface
import androidx.compose.runtime.AbstractApplier
import androidx.compose.runtime.Composition
import androidx.compose.runtime.MonotonicFrameClock
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import app.linkpoint.core.scene.CameraMode
import app.linkpoint.core.scene.CameraRig
import app.linkpoint.core.scene.Quat
import app.linkpoint.core.scene.Vec3
import app.linkpoint.viewer.xr.HandheldGyroViewfinderController
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI

@OptIn(ExperimentalCoroutinesApi::class)
class GyroViewfinderLifecycleEffectTest {
    private object EmptyApplier : AbstractApplier<Unit>(Unit) {
        override fun insertTopDown(
            index: Int,
            instance: Unit,
        ) = Unit

        override fun insertBottomUp(
            index: Int,
            instance: Unit,
        ) = Unit

        override fun remove(
            index: Int,
            count: Int,
        ) = Unit

        override fun move(
            from: Int,
            to: Int,
            count: Int,
        ) = Unit

        override fun onClear() = Unit
    }

    private object ImmediateFrameClock : MonotonicFrameClock {
        private var frameTimeNanos = 0L

        override suspend fun <R> withFrameNanos(onFrame: (frameTimeNanos: Long) -> R): R {
            frameTimeNanos += 16_000_000L
            return onFrame(frameTimeNanos)
        }
    }

    private fun degToRad(deg: Float): Float = (deg * PI / 180.0).toFloat()

    private fun TestScope.flushCompose() {
        Snapshot.sendApplyNotifications()
        advanceUntilIdle()
        Snapshot.sendApplyNotifications()
        advanceUntilIdle()
    }

    private fun createController(
        onStart: () -> Unit = {},
        onStop: () -> Unit = {},
    ): HandheldGyroViewfinderController = HandheldGyroViewfinderController(
        hasSensor = true,
        displayRotationProvider = { Surface.ROTATION_0 },
        onStartSensor = {
            onStart()
            true
        },
        onStopSensor = onStop,
        smoothingAlpha = 1.0f,
    )

    @Test
    fun lockFramingPreservesCameraRigGuardAndBlocksHandheldGyroWhilePausingSensor() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val frameContext = dispatcher + ImmediateFrameClock
        val recomposer = Recomposer(frameContext)
        val recomposerJob = launch(frameContext) { recomposer.runRecomposeAndApplyChanges() }
        val composition = Composition(EmptyApplier, recomposer)

        var registerCount = 0
        var unregisterCount = 0
        val controller = createController(
            onStart = { registerCount++ },
            onStop = { unregisterCount++ },
        )
        val rig = CameraRig().apply {
            selectMode(CameraMode.ORBIT)
            yaw = 0.25f
            pitch = 0.2f
            lockedYawOffset = 0.1f
        }
        var isWorldResumed by mutableStateOf(true)
        var activeTool by mutableStateOf(ActiveWorldTool.PHOTOTOOLS)

        try {
            advanceUntilIdle()
            Snapshot.sendApplyNotifications()
            composition.setContent {
                val gyroViewfinderState by controller.state.collectAsState()
                GyroViewfinderLifecycleEffect(
                    gyroViewfinder = controller,
                    cameraRig = rig,
                    isWorldResumed = isWorldResumed,
                    activeTool = activeTool,
                    gyroViewfinderState = gyroViewfinderState,
                )
            }
            flushCompose()

            assertFalse("Guard must stay false before enabling viewfinder", rig.gyroViewfinderActive)
            assertFalse("Sensor must stay unregistered before enabling viewfinder", controller.isSensorRegistered)
            assertNotNull("onCameraDelta must be wired on mount", controller.onCameraDelta)

            // Enable viewfinder while Phototools is open.
            controller.setEnabled(true)
            flushCompose()

            assertTrue("Enabling viewfinder must activate CameraRig guard", rig.gyroViewfinderActive)
            assertTrue("Enabling viewfinder while resumed must register sensor", controller.isSensorRegistered)
            assertEquals(1, registerCount)

            // Aim camera with viewfinder delta.
            assertNotNull(controller.processRawQuaternion(Quat.IDENTITY))
            assertNotNull(controller.processRawQuaternion(Quat.fromAxisAngle(Vec3(0f, 1f, 0f), degToRad(20f))))
            val framedYaw = rig.yaw
            val framedPitch = rig.pitch
            val framedRoll = rig.rollDegrees
            val framedLockedOffset = rig.lockedYawOffset

            // Lock Framing: sensor stops, but gyroViewfinderActive must remain true so handheld gyro stays blocked.
            controller.setLocked(true)
            flushCompose()

            assertTrue("Lock Framing must preserve CameraRig.gyroViewfinderActive", rig.gyroViewfinderActive)
            assertFalse("Lock Framing must stop hardware sensor tracking", controller.isSensorRegistered)
            assertNotNull("Lock Framing must keep onCameraDelta wired", controller.onCameraDelta)
            assertEquals(1, unregisterCount)

            rig.applyGyroDelta(deltaYaw = 0.6f, deltaPitch = -0.3f)
            assertEquals("applyGyroDelta must remain blocked while locked", framedYaw, rig.yaw, 1e-6f)
            assertEquals("applyGyroDelta pitch must remain blocked while locked", framedPitch, rig.pitch, 1e-6f)
            assertEquals("applyGyroDelta roll must remain blocked while locked", framedRoll, rig.rollDegrees, 1e-6f)
            assertEquals("applyGyroDelta lockedYawOffset must remain blocked while locked", framedLockedOffset, rig.lockedYawOffset, 1e-6f)

            rig.recenterGyro(avatarYaw = -1.5f)
            assertEquals("recenterGyro must remain blocked while locked", framedYaw, rig.yaw, 1e-6f)
            assertEquals("recenterGyro pitch must remain blocked while locked", framedPitch, rig.pitch, 1e-6f)
            assertEquals("recenterGyro lockedYawOffset must remain blocked while locked", framedLockedOffset, rig.lockedYawOffset, 1e-6f)

            // Touch orbit while locked must continue updating the viewfinder anchor because gyroViewfinderActive is true.
            rig.orbit(deltaYaw = 0.3f, deltaPitch = 0f)

            // Unlock Framing: sensor resumes and zero delta reflects the orbit-advanced anchor (0.25f + 0.3f = 0.55f)
            // rather than the pre-orbit anchor (0.25f).
            controller.setLocked(false)
            flushCompose()

            assertTrue("Unlocking must preserve CameraRig.gyroViewfinderActive", rig.gyroViewfinderActive)
            assertTrue("Unlocking must resume hardware sensor tracking", controller.isSensorRegistered)
            assertEquals(2, registerCount)

            assertNotNull(controller.processRawQuaternion(Quat.IDENTITY))
            assertEquals(
                "Orbit while locked must advance gyroAnchorYaw by deltaYaw (0.25f + 0.3f)",
                CameraRig.wrapAngle(0.25f + 0.3f),
                rig.yaw,
                1e-4f,
            )
        } finally {
            composition.dispose()
            recomposer.cancel()
            recomposerJob.cancel()
        }
    }

    @Test
    fun lifecyclePausePreservesCameraRigGuardWhileUnlockedAndLocked() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val frameContext = dispatcher + ImmediateFrameClock
        val recomposer = Recomposer(frameContext)
        val recomposerJob = launch(frameContext) { recomposer.runRecomposeAndApplyChanges() }
        val composition = Composition(EmptyApplier, recomposer)

        var registerCount = 0
        var unregisterCount = 0
        val controller = createController(
            onStart = { registerCount++ },
            onStop = { unregisterCount++ },
        )
        val rig = CameraRig().apply {
            selectMode(CameraMode.ORBIT)
            yaw = 0.5f
            pitch = 0.25f
        }
        var isWorldResumed by mutableStateOf(true)
        var activeTool by mutableStateOf(ActiveWorldTool.PHOTOTOOLS)

        try {
            advanceUntilIdle()
            Snapshot.sendApplyNotifications()
            composition.setContent {
                val gyroViewfinderState by controller.state.collectAsState()
                GyroViewfinderLifecycleEffect(
                    gyroViewfinder = controller,
                    cameraRig = rig,
                    isWorldResumed = isWorldResumed,
                    activeTool = activeTool,
                    gyroViewfinderState = gyroViewfinderState,
                )
            }
            flushCompose()

            controller.setEnabled(true)
            flushCompose()
            assertTrue(rig.gyroViewfinderActive)
            assertTrue(controller.isSensorRegistered)
            assertEquals(1, registerCount)

            // Pause while unlocked: sensor stops, CameraRig guard stays active.
            isWorldResumed = false
            flushCompose()
            assertFalse("Pausing world must unregister sensor", controller.isSensorRegistered)
            assertTrue("Pausing world must preserve CameraRig.gyroViewfinderActive", rig.gyroViewfinderActive)
            assertEquals(1, unregisterCount)
            rig.applyGyroDelta(deltaYaw = 0.4f, deltaPitch = 0.1f)
            assertEquals(0.5f, rig.yaw, 1e-6f)

            // Resume while unlocked: sensor resumes.
            isWorldResumed = true
            flushCompose()
            assertTrue("Resuming world while unlocked must re-register sensor", controller.isSensorRegistered)
            assertTrue(rig.gyroViewfinderActive)
            assertEquals(2, registerCount)

            // Lock, then pause and resume: sensor stays stopped and guard stays active throughout.
            controller.setLocked(true)
            flushCompose()
            assertFalse(controller.isSensorRegistered)
            assertTrue(rig.gyroViewfinderActive)
            assertEquals(2, unregisterCount)

            isWorldResumed = false
            flushCompose()
            assertFalse("Pausing while locked must keep sensor stopped", controller.isSensorRegistered)
            assertTrue("Pausing while locked must preserve CameraRig.gyroViewfinderActive", rig.gyroViewfinderActive)
            rig.recenterGyro(avatarYaw = -1.0f)
            assertEquals(0.5f, rig.yaw, 1e-6f)

            isWorldResumed = true
            flushCompose()
            assertFalse("Resuming while still locked must not start sensor tracking", controller.isSensorRegistered)
            assertTrue("Resuming while locked must preserve CameraRig.gyroViewfinderActive", rig.gyroViewfinderActive)
            assertEquals(2, registerCount)
        } finally {
            composition.dispose()
            recomposer.cancel()
            recomposerJob.cancel()
        }
    }

    @Test
    fun closingPhototoolsClearsGuardAndReopeningWhileLockedRestoresGuardWithoutTracking() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val frameContext = dispatcher + ImmediateFrameClock
        val recomposer = Recomposer(frameContext)
        val recomposerJob = launch(frameContext) { recomposer.runRecomposeAndApplyChanges() }
        val composition = Composition(EmptyApplier, recomposer)

        var registerCount = 0
        val controller = createController(onStart = { registerCount++ })
        val rig = CameraRig().apply {
            selectMode(CameraMode.ORBIT)
            yaw = 0.3f
            pitch = 0.2f
        }
        var isWorldResumed by mutableStateOf(true)
        var activeTool by mutableStateOf(ActiveWorldTool.PHOTOTOOLS)

        try {
            advanceUntilIdle()
            Snapshot.sendApplyNotifications()
            composition.setContent {
                val gyroViewfinderState by controller.state.collectAsState()
                GyroViewfinderLifecycleEffect(
                    gyroViewfinder = controller,
                    cameraRig = rig,
                    isWorldResumed = isWorldResumed,
                    activeTool = activeTool,
                    gyroViewfinderState = gyroViewfinderState,
                )
            }
            flushCompose()

            controller.setEnabled(true)
            flushCompose()
            controller.setLocked(true)
            flushCompose()
            assertTrue(rig.gyroViewfinderActive)
            assertFalse(controller.isSensorRegistered)
            assertEquals(1, registerCount)

            // Closing Phototools must clear the guard so standard handheld gyro deltas work again.
            activeTool = ActiveWorldTool.NONE
            flushCompose()
            assertFalse("Closing Phototools must clear CameraRig.gyroViewfinderActive", rig.gyroViewfinderActive)
            assertFalse(controller.isSensorRegistered)

            rig.applyGyroDelta(deltaYaw = 0.25f, deltaPitch = 0f)
            assertEquals(CameraRig.wrapAngle(0.55f), rig.yaw, 1e-5f)

            // Reopening Phototools while enabled && locked must restore gyroViewfinderActive without starting sensor tracking.
            val yawBeforeReopen = rig.yaw
            activeTool = ActiveWorldTool.PHOTOTOOLS
            flushCompose()
            assertTrue(
                "Reopening Phototools while enabled & locked must re-establish gyroViewfinderActive",
                rig.gyroViewfinderActive,
            )
            assertFalse(
                "Reopening Phototools while locked must not start hardware sensor tracking",
                controller.isSensorRegistered,
            )
            assertEquals("Sensor must not re-register while locked", 1, registerCount)

            rig.applyGyroDelta(deltaYaw = 0.5f, deltaPitch = 0.1f)
            rig.recenterGyro(avatarYaw = -1.2f)
            assertEquals(
                "Handheld gyro must be blocked again after reopening Phototools while locked",
                yawBeforeReopen,
                rig.yaw,
                1e-6f,
            )
        } finally {
            composition.dispose()
            recomposer.cancel()
            recomposerJob.cancel()
        }
    }

    @Test
    fun disablingViewfinderAndDisposingCompositionClearCameraRigGuard() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val frameContext = dispatcher + ImmediateFrameClock
        val recomposer = Recomposer(frameContext)
        val recomposerJob = launch(frameContext) { recomposer.runRecomposeAndApplyChanges() }
        val composition = Composition(EmptyApplier, recomposer)

        val controller = createController()
        val rig = CameraRig().apply {
            selectMode(CameraMode.ORBIT)
            yaw = 0.1f
            pitch = 0.2f
        }
        var isWorldResumed by mutableStateOf(true)
        var activeTool by mutableStateOf(ActiveWorldTool.PHOTOTOOLS)

        try {
            advanceUntilIdle()
            Snapshot.sendApplyNotifications()
            composition.setContent {
                val gyroViewfinderState by controller.state.collectAsState()
                GyroViewfinderLifecycleEffect(
                    gyroViewfinder = controller,
                    cameraRig = rig,
                    isWorldResumed = isWorldResumed,
                    activeTool = activeTool,
                    gyroViewfinderState = gyroViewfinderState,
                )
            }
            flushCompose()

            // Enable then disable: guard must clear and sensor must stop.
            controller.setEnabled(true)
            flushCompose()
            assertTrue(rig.gyroViewfinderActive)
            assertTrue(controller.isSensorRegistered)

            controller.setEnabled(false)
            flushCompose()
            assertFalse("Disabling viewfinder must clear CameraRig.gyroViewfinderActive", rig.gyroViewfinderActive)
            assertFalse("Disabling viewfinder must stop sensor tracking", controller.isSensorRegistered)
            rig.applyGyroDelta(deltaYaw = 0.2f, deltaPitch = 0f)
            assertEquals(CameraRig.wrapAngle(0.3f), rig.yaw, 1e-5f)

            // Re-enable, lock, and dispose composition: unmount must stop tracking, clear callback, and clear guard.
            controller.setEnabled(true)
            flushCompose()
            controller.setLocked(true)
            flushCompose()
            assertTrue(rig.gyroViewfinderActive)
            assertNotNull(controller.onCameraDelta)

            composition.dispose()
            assertFalse("Disposing composition must stop sensor tracking", controller.isSensorRegistered)
            assertNull("Disposing composition must clear onCameraDelta", controller.onCameraDelta)
            assertFalse("Disposing composition must clear CameraRig.gyroViewfinderActive", rig.gyroViewfinderActive)
        } finally {
            composition.dispose()
            recomposer.cancel()
            recomposerJob.cancel()
        }
    }
}
