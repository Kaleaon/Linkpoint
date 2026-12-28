package app.linkpoint.viewer.ui.poser

import app.linkpoint.core.scene.FaceCaptureFrame
import app.linkpoint.core.scene.FaceHeadEulerDeg
import app.linkpoint.viewer.PrivacyShieldState
import app.linkpoint.viewer.world.DevicePowerState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveFacePuppeteerControllerTest {

    private class FakeCameraSessionFactory : LiveFaceCameraSessionFactory {
        var startCount: Int = 0
        var closeCount: Int = 0
        var activeSessions: Int = 0
        var onFrame: ((FaceCaptureFrame?) -> Unit)? = null
        var onError: ((Throwable) -> Unit)? = null
        var shouldProcessFrame: (() -> Boolean)? = null

        override fun start(
            useFrontCamera: Boolean,
            onFrame: (FaceCaptureFrame?) -> Unit,
            onError: (Throwable) -> Unit,
            shouldProcessFrame: () -> Boolean,
        ): LiveFaceCameraSession {
            startCount++
            activeSessions++
            this.onFrame = onFrame
            this.onError = onError
            this.shouldProcessFrame = shouldProcessFrame
            var closed = false
            return object : LiveFaceCameraSession {
                override fun close() {
                    if (!closed) {
                        closed = true
                        closeCount++
                        activeSessions--
                    }
                }
            }
        }
    }

    @Test
    fun liveFramesSmoothWithEmaAndClearImmediatelyOnToggleOff() {
        var nowMs = 1_000L
        val factory = FakeCameraSessionFactory()
        val controller = LiveFacePuppeteerController(
            sessionFactory = factory,
            clockMs = { nowMs },
        )

        controller.setEnabled(true)
        assertEquals(1, factory.startCount)
        assertEquals(1, factory.activeSessions)
        assertTrue(controller.state.value.isStreaming)

        val openFrame = FaceCaptureFrame(
            blendshapes = mapOf("jawOpen" to 1.0f, "mouthSmileLeft" to 0.8f),
            headEulerDeg = FaceHeadEulerDeg(pitchDeg = 10f, yawDeg = 12f, rollDeg = 4f),
        )
        factory.onFrame!!.invoke(openFrame)
        val firstOverride = controller.liveFaceOverrides.value
        assertFalse(firstOverride.isEmpty)
        assertNotNull(firstOverride.rotations["mHead"])
        assertNotNull(firstOverride.rotations["mFaceJaw"])
        assertTrue(controller.state.value.faceDetected)

        // Second identical frame moves further toward target due to 0.4f EMA smoothing
        nowMs += 40L
        factory.onFrame!!.invoke(openFrame)
        val secondOverride = controller.liveFaceOverrides.value
        assertTrue(
            "Consecutive smoothed jaw quaternions should progress toward target",
            secondOverride.rotations["mFaceJaw"] != firstOverride.rotations["mFaceJaw"],
        )

        // Toggle off closes CameraX/FaceLandmarker immediately and clears overrides
        controller.setEnabled(false)
        assertEquals(1, factory.closeCount)
        assertEquals(0, factory.activeSessions)
        assertFalse(controller.state.value.isStreaming)
        assertTrue(controller.liveFaceOverrides.value.isEmpty)
    }

    @Test
    fun severeThermalBatterySaverAndPrivacyShieldStopCameraImmediately() {
        val scenarios = listOf(
            LiveFaceGuardrailConditions(powerState = DevicePowerState(isSevereThermal = true)) to LiveFacePauseReason.SEVERE_THERMAL,
            LiveFaceGuardrailConditions(powerState = DevicePowerState(appBatterySaver = true)) to LiveFacePauseReason.BATTERY_SAVER,
            LiveFaceGuardrailConditions(powerState = DevicePowerState(osPowerSaveMode = true)) to LiveFacePauseReason.BATTERY_SAVER,
            LiveFaceGuardrailConditions(privacyShield = PrivacyShieldState(manualEnabled = true)) to LiveFacePauseReason.PRIVACY_SHIELD,
            LiveFaceGuardrailConditions(privacyShield = PrivacyShieldState(screenRecordingActive = true)) to LiveFacePauseReason.PRIVACY_SHIELD,
        )

        for ((blockedConditions, expectedReason) in scenarios) {
            val factory = FakeCameraSessionFactory()
            val controller = LiveFacePuppeteerController(sessionFactory = factory, clockMs = { 1_000L })

            controller.setEnabled(true)
            factory.onFrame!!.invoke(FaceCaptureFrame(blendshapes = mapOf("jawOpen" to 0.8f)))
            assertFalse(controller.liveFaceOverrides.value.isEmpty)

            controller.updateConditions(blockedConditions)

            assertEquals("Camera must close immediately for $expectedReason", 1, factory.closeCount)
            assertEquals("No active camera sessions should remain for $expectedReason", 0, factory.activeSessions)
            assertFalse(controller.state.value.isStreaming)
            assertEquals(expectedReason, controller.state.value.pauseReason)
            assertTrue("Live face overrides must clear so voice lip-sync resumes", controller.liveFaceOverrides.value.isEmpty)
            assertNotNull("Pause notice resource should exist for $expectedReason", resolveLiveFacePauseNoticeRes(expectedReason))
        }
    }

    @Test
    fun moderateThermalPressureThrottlesInferenceCadenceWithoutStoppingCamera() {
        var nowMs = 1_000L
        val factory = FakeCameraSessionFactory()
        val controller = LiveFacePuppeteerController(
            sessionFactory = factory,
            clockMs = { nowMs },
        )

        controller.setEnabled(true)
        assertTrue(factory.shouldProcessFrame!!.invoke())
        nowMs += 33L
        assertTrue("Normal cadence allows ~30 FPS (33ms)", factory.shouldProcessFrame!!.invoke())

        // Moderate thermal load slows cadence to 100ms (~10 FPS) while keeping camera active
        controller.updateConditions(
            LiveFaceGuardrailConditions(
                powerState = DevicePowerState(thermalThrottling = true, isSevereThermal = false),
            ),
        )
        assertTrue(controller.state.value.isStreaming)
        assertTrue(controller.state.value.throttledCadence)
        assertEquals(0, factory.closeCount)

        nowMs += 50L
        assertFalse("Throttled cadence must drop frames arriving before 100ms", factory.shouldProcessFrame!!.invoke())
        nowMs += 55L
        assertTrue("Throttled cadence must allow frame after 100ms", factory.shouldProcessFrame!!.invoke())
    }

    @Test
    fun backgroundingDisconnectAndFreezeFrameReleaseCameraImmediately() {
        val factory = FakeCameraSessionFactory()
        val controller = LiveFacePuppeteerController(sessionFactory = factory, clockMs = { 1_000L })

        // Freeze frame pauses camera and clears overrides, then resumes when unfrozen
        controller.setEnabled(true)
        assertEquals(1, factory.activeSessions)
        controller.updateConditions(LiveFaceGuardrailConditions(freezeFrameEnabled = true))
        assertEquals(0, factory.activeSessions)
        assertEquals(LiveFacePauseReason.FREEZE_FRAME, controller.state.value.pauseReason)
        controller.updateConditions(LiveFaceGuardrailConditions(freezeFrameEnabled = false))
        assertEquals(1, factory.activeSessions)
        assertTrue(controller.state.value.isStreaming)

        // Backgrounding releases immediately
        controller.onBackgrounded()
        assertEquals(0, factory.activeSessions)
        assertFalse(controller.state.value.isStreaming)
        assertEquals(LiveFacePauseReason.BACKGROUNDED, controller.state.value.pauseReason)

        // Re-enable in foreground, then disconnect releases immediately
        controller.updateConditions(LiveFaceGuardrailConditions(inForeground = true, sessionConnected = true))
        controller.setEnabled(true)
        assertEquals(1, factory.activeSessions)
        controller.onSessionDisconnected()
        assertEquals(0, factory.activeSessions)
        assertFalse(controller.state.value.isStreaming)
        assertEquals(LiveFacePauseReason.DISCONNECTED, controller.state.value.pauseReason)
    }
}
