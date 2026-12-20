package app.linkpoint.viewer.ui.components

import android.os.Build
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.model.MeanCollisionEvent
import app.linkpoint.core.model.MeanCollisionType
import app.linkpoint.core.model.PaymentDirection
import app.linkpoint.core.model.PaymentNotice
import app.linkpoint.core.model.PaymentStatus
import app.linkpoint.core.model.TeleportPhase
import app.linkpoint.core.model.TeleportSessionState
import app.linkpoint.viewer.handleActivityPaused
import app.linkpoint.viewer.handleActivityTouchEvent
import app.linkpoint.viewer.handleInputDeviceRemoved
import app.linkpoint.viewer.handleWindowFocusChanged
import app.linkpoint.viewer.input.WorldInputController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class WorldHapticEngineTest {

    private class FakeWorldHapticBackend(
        override var sdkInt: Int = Build.VERSION_CODES.UPSIDE_DOWN_CAKE,
        var systemHapticsEnabled: Boolean = true,
        var phoneVibrator: Boolean = true,
        var phoneAmplitudeControl: Boolean = true,
        var supportedPrimitives: Set<HapticPrimitive> = HapticPrimitive.entries.toSet(),
        val gamepadVibrators: MutableMap<Int, IntArray> = mutableMapOf(),
    ) : WorldHapticBackend {
        val playedCompositions = mutableListOf<List<PrimitiveStep>>()
        val playedWaveforms = mutableListOf<WaveformPattern>()
        val playedOneShots = mutableListOf<OneShotPulse>()
        val playedGamepadRumbles = mutableListOf<Triple<Int, IntArray, GamepadRumblePattern>>()
        var phoneCancelCount: Int = 0
        val cancelledGamepads = mutableListOf<Int>()

        override fun isSystemHapticsEnabled(): Boolean = systemHapticsEnabled

        override fun hasPhoneVibrator(): Boolean = phoneVibrator

        override fun hasPhoneAmplitudeControl(): Boolean = phoneAmplitudeControl

        override fun arePhonePrimitivesSupported(primitives: List<HapticPrimitive>): Boolean = primitives.all { it in supportedPrimitives }

        override fun playPhoneComposition(steps: List<PrimitiveStep>): Boolean {
            playedCompositions += steps
            return true
        }

        override fun playPhoneWaveform(pattern: WaveformPattern): Boolean {
            playedWaveforms += pattern
            return true
        }

        override fun playPhoneOneShot(pulse: OneShotPulse): Boolean {
            playedOneShots += pulse
            return true
        }

        override fun cancelPhone() {
            phoneCancelCount++
        }

        override fun queryGamepadVibratorIds(deviceId: Int): IntArray = gamepadVibrators[deviceId] ?: IntArray(0)

        override fun playGamepadRumble(
            deviceId: Int,
            vibratorIds: IntArray,
            rumble: GamepadRumblePattern,
        ): Boolean {
            playedGamepadRumbles += Triple(deviceId, vibratorIds, rumble)
            return true
        }

        override fun cancelGamepad(deviceId: Int) {
            cancelledGamepads += deviceId
        }
    }

    @Test
    fun allWorldEventsSynthesizeDistinctPatterns() {
        val events = listOf(
            WorldHapticEvent.CollisionImpact(magnitude = 5f, type = MeanCollisionType.PHYSICAL_OBJECT),
            WorldHapticEvent.TeleportStart,
            WorldHapticEvent.TeleportFinish,
            WorldHapticEvent.TeleportFailed,
            WorldHapticEvent.PaymentConfirmed(amount = 250),
            WorldHapticEvent.SitTransition(seated = true),
            WorldHapticEvent.SitTransition(seated = false),
            WorldHapticEvent.FlightLanding,
        )

        val patterns = events.map { WorldHapticEngine.synthesizePattern(it, intensityScale = 1.0f) }
        // Every event produces non-empty primitives, valid waveforms, positive one-shots, and dual-motor rumble.
        for (p in patterns) {
            assertTrue(p.primitives.isNotEmpty())
            assertEquals(p.waveform.timingsMs.size, p.waveform.amplitudes.size)
            assertTrue(p.oneShot.durationMs > 0L)
            assertTrue(p.oneShot.amplitude in 1..255)
            assertEquals(p.gamepadRumble.heavyMotor.timingsMs.size, p.gamepadRumble.heavyMotor.amplitudes.size)
            assertEquals(p.gamepadRumble.lightMotor.timingsMs.size, p.gamepadRumble.lightMotor.amplitudes.size)
        }
        // Distinct primitive signatures across all catalog entries.
        assertEquals(events.size, patterns.map { it.primitives }.toSet().size)
    }

    @Test
    fun gizmoEventsSynthesizeClickAndTickPrimitivesAndRespectCooldown() {
        val selectPattern = WorldHapticEngine.synthesizePattern(WorldHapticEvent.GizmoAxisSelect, 1.0f)
        val snapTickPattern = WorldHapticEngine.synthesizePattern(
            WorldHapticEvent.GizmoSnapDetent(isZeroCrossing = false),
            1.0f,
        )
        val zeroCrossingPattern = WorldHapticEngine.synthesizePattern(
            WorldHapticEvent.GizmoSnapDetent(isZeroCrossing = true),
            1.0f,
        )

        assertEquals(HapticPrimitive.CLICK, selectPattern.primitives.single().primitive)
        assertEquals(HapticPrimitive.TICK, snapTickPattern.primitives.single().primitive)
        assertEquals(HapticPrimitive.CLICK, zeroCrossingPattern.primitives.single().primitive)

        val backend = FakeWorldHapticBackend()
        var nowMs = 1_000L
        val engine = WorldHapticEngine(
            backend = backend,
            settingsProvider = { WorldHapticSettings() },
            clockMs = { nowMs },
        )

        assertEquals(
            WorldHapticDispatchResult.PLAYED_PHONE_COMPOSITION,
            engine.dispatch(WorldHapticEvent.GizmoAxisSelect),
        )
        assertEquals(
            WorldHapticDispatchResult.PLAYED_PHONE_COMPOSITION,
            engine.dispatch(WorldHapticEvent.GizmoSnapDetent(isZeroCrossing = false)),
        )
        // Within 35ms cooldown, second snap tick is throttled.
        nowMs += 10L
        assertEquals(
            WorldHapticDispatchResult.THROTTLED_COOLDOWN,
            engine.dispatch(WorldHapticEvent.GizmoSnapDetent(isZeroCrossing = false)),
        )
        // After cooldown elapses, zero-crossing detent plays.
        nowMs += 30L
        assertEquals(
            WorldHapticDispatchResult.PLAYED_PHONE_COMPOSITION,
            engine.dispatch(WorldHapticEvent.GizmoSnapDetent(isZeroCrossing = true)),
        )
    }

    @Test
    fun collisionMagnitudeAndIntensityScaleMonotonically() {
        val lightBump = WorldHapticEngine.synthesizePattern(
            WorldHapticEvent.CollisionImpact(magnitude = 0.5f, type = MeanCollisionType.BUMP),
            intensityScale = 1.0f,
        )
        val heavyPush = WorldHapticEngine.synthesizePattern(
            WorldHapticEvent.CollisionImpact(magnitude = 9.0f, type = MeanCollisionType.PUSH_OBJECT),
            intensityScale = 1.0f,
        )
        assertTrue(heavyPush.primitives.first().scale > lightBump.primitives.first().scale)
        assertTrue(heavyPush.oneShot.amplitude > lightBump.oneShot.amplitude)
        assertTrue(heavyPush.oneShot.durationMs > lightBump.oneShot.durationMs)
        assertTrue(
            heavyPush.gamepadRumble.heavyMotor.amplitudes.max() >
                lightBump.gamepadRumble.heavyMotor.amplitudes.max(),
        )

        val fullIntensity = WorldHapticEngine.synthesizePattern(WorldHapticEvent.TeleportFinish, intensityScale = 1.0f)
        val lowIntensity = WorldHapticEngine.synthesizePattern(WorldHapticEvent.TeleportFinish, intensityScale = 0.25f)
        assertTrue(fullIntensity.primitives.last().scale > lowIntensity.primitives.last().scale)
        assertTrue(fullIntensity.oneShot.amplitude > lowIntensity.oneShot.amplitude)
    }

    @Test
    fun apiLevelFallbackSelectionDegradesCleanlyAcrossApi29To37() {
        // API 30+ with primitive support -> COMPOSITION
        assertEquals(
            PhoneHapticMode.COMPOSITION,
            WorldHapticEngine.resolvePhoneHapticMode(
                sdkInt = Build.VERSION_CODES.R,
                hasVibrator = true,
                hasAmplitudeControl = true,
                supportsAllPrimitives = true,
            ),
        )
        // API 30+ without primitive support, with amplitude control -> WAVEFORM
        assertEquals(
            PhoneHapticMode.WAVEFORM,
            WorldHapticEngine.resolvePhoneHapticMode(
                sdkInt = Build.VERSION_CODES.UPSIDE_DOWN_CAKE,
                hasVibrator = true,
                hasAmplitudeControl = true,
                supportsAllPrimitives = false,
            ),
        )
        // API 29 with amplitude control -> WAVEFORM (never COMPOSITION even if flag were true)
        assertEquals(
            PhoneHapticMode.WAVEFORM,
            WorldHapticEngine.resolvePhoneHapticMode(
                sdkInt = Build.VERSION_CODES.Q,
                hasVibrator = true,
                hasAmplitudeControl = true,
                supportsAllPrimitives = true,
            ),
        )
        // API 29 without amplitude control -> ONE_SHOT
        assertEquals(
            PhoneHapticMode.ONE_SHOT,
            WorldHapticEngine.resolvePhoneHapticMode(
                sdkInt = Build.VERSION_CODES.Q,
                hasVibrator = true,
                hasAmplitudeControl = false,
                supportsAllPrimitives = false,
            ),
        )
        // No vibrator -> NONE
        assertEquals(
            PhoneHapticMode.NONE,
            WorldHapticEngine.resolvePhoneHapticMode(
                sdkInt = Build.VERSION_CODES.UPSIDE_DOWN_CAKE,
                hasVibrator = false,
                hasAmplitudeControl = false,
                supportsAllPrimitives = false,
            ),
        )
    }

    @Test
    fun engineDispatchesCompositionWaveformAndOneShotByCapabilities() {
        var nowMs = 1_000L
        val backend = FakeWorldHapticBackend(sdkInt = Build.VERSION_CODES.R)
        val engine = WorldHapticEngine(
            backend = backend,
            settingsProvider = { WorldHapticSettings() },
            clockMs = { nowMs },
        )

        assertEquals(
            WorldHapticDispatchResult.PLAYED_PHONE_COMPOSITION,
            engine.dispatch(WorldHapticEvent.FlightLanding),
        )
        assertEquals(1, backend.playedCompositions.size)

        // Drop primitive support -> degrades to waveform.
        nowMs += 500L
        backend.supportedPrimitives = emptySet()
        assertEquals(
            WorldHapticDispatchResult.PLAYED_PHONE_WAVEFORM,
            engine.dispatch(WorldHapticEvent.FlightLanding),
        )
        assertEquals(1, backend.playedWaveforms.size)

        // API 29 without amplitude control -> degrades to one-shot.
        nowMs += 500L
        backend.sdkInt = Build.VERSION_CODES.Q
        backend.phoneAmplitudeControl = false
        assertEquals(
            WorldHapticDispatchResult.PLAYED_PHONE_ONE_SHOT,
            engine.dispatch(WorldHapticEvent.FlightLanding),
        )
        assertEquals(1, backend.playedOneShots.size)
    }

    @Test
    fun perEventCooldownAndBurstRateLimitingThrottleSpam() {
        var nowMs = 1_000L
        val backend = FakeWorldHapticBackend()
        val engine = WorldHapticEngine(
            backend = backend,
            settingsProvider = { WorldHapticSettings() },
            clockMs = { nowMs },
            maxBurstEvents = 3,
            burstWindowMs = 1_000L,
        )

        // First collision succeeds; immediate duplicate within 140ms cooldown is throttled.
        assertEquals(
            WorldHapticDispatchResult.PLAYED_PHONE_COMPOSITION,
            engine.dispatch(WorldHapticEvent.CollisionImpact(3f)),
        )
        nowMs += 50L
        assertEquals(
            WorldHapticDispatchResult.THROTTLED_COOLDOWN,
            engine.dispatch(WorldHapticEvent.CollisionImpact(4f)),
        )

        // After cooldown, collision succeeds again (burst count = 2).
        nowMs += 100L
        assertEquals(
            WorldHapticDispatchResult.PLAYED_PHONE_COMPOSITION,
            engine.dispatch(WorldHapticEvent.CollisionImpact(4f)),
        )

        // Third distinct event within burst window succeeds (burst count = 3).
        nowMs += 50L
        assertEquals(
            WorldHapticDispatchResult.PLAYED_PHONE_COMPOSITION,
            engine.dispatch(WorldHapticEvent.PaymentConfirmed(100)),
        )

        // Fourth event within 1000ms window hits global burst cap.
        nowMs += 50L
        assertEquals(
            WorldHapticDispatchResult.THROTTLED_BURST,
            engine.dispatch(WorldHapticEvent.FlightLanding),
        )

        // Once the sliding window advances past 1000ms from first dispatch, next event succeeds.
        nowMs = 2_050L
        assertEquals(
            WorldHapticDispatchResult.PLAYED_PHONE_COMPOSITION,
            engine.dispatch(WorldHapticEvent.FlightLanding),
        )
    }

    @Test
    fun activeGamepadRoutesDualMotorRumbleOnApi31PlusAndFallsBackSafely() {
        var nowMs = 1_000L
        var activeGamepadId: Int? = 42
        var settings = WorldHapticSettings(gamepadRumbleEnabled = true)
        val backend = FakeWorldHapticBackend(
            sdkInt = Build.VERSION_CODES.S,
            gamepadVibrators = mutableMapOf(42 to intArrayOf(0, 1)),
        )
        val engine = WorldHapticEngine(
            backend = backend,
            settingsProvider = { settings },
            activeGamepadIdProvider = { activeGamepadId },
            clockMs = { nowMs },
        )

        // Dual-motor gamepad on API 31+ receives rumble; phone stays silent.
        assertEquals(
            WorldHapticDispatchResult.PLAYED_GAMEPAD,
            engine.dispatch(WorldHapticEvent.CollisionImpact(6f, MeanCollisionType.PUSH_OBJECT)),
        )
        assertEquals(1, backend.playedGamepadRumbles.size)
        assertEquals(42, backend.playedGamepadRumbles.first().first)
        assertTrue(backend.playedGamepadRumbles.first().second.contentEquals(intArrayOf(0, 1)))
        assertEquals(0, backend.playedCompositions.size)

        // Gamepad with empty vibratorIds falls back safely to phone.
        nowMs += 500L
        backend.gamepadVibrators[42] = IntArray(0)
        assertEquals(
            WorldHapticDispatchResult.PLAYED_PHONE_COMPOSITION,
            engine.dispatch(WorldHapticEvent.TeleportFinish),
        )
        assertEquals(1, backend.playedCompositions.size)

        // Restore vibrators, disable gamepad rumble setting -> routes to phone.
        nowMs += 500L
        backend.gamepadVibrators[42] = intArrayOf(0, 1)
        settings = settings.copy(gamepadRumbleEnabled = false)
        assertEquals(
            WorldHapticDispatchResult.PLAYED_PHONE_COMPOSITION,
            engine.dispatch(WorldHapticEvent.PaymentConfirmed(50)),
        )
        assertEquals(2, backend.playedCompositions.size)

        // API 30 with active gamepad -> falls back to phone (InputDevice.getVibratorManager is API 31+).
        nowMs += 500L
        settings = settings.copy(gamepadRumbleEnabled = true)
        backend.sdkInt = Build.VERSION_CODES.R
        assertEquals(
            WorldHapticDispatchResult.PLAYED_PHONE_COMPOSITION,
            engine.dispatch(WorldHapticEvent.SitTransition(seated = true)),
        )
        assertEquals(3, backend.playedCompositions.size)

        // cancelAll cancels phone and last rumbled gamepad.
        activeGamepadId = null
        engine.cancelAll()
        assertEquals(1, backend.phoneCancelCount)
        assertTrue(42 in backend.cancelledGamepads)
    }

    @Test
    fun settingsDndSystemHapticsAndBackgroundSuppressOutput() {
        var nowMs = 1_000L
        var settings = WorldHapticSettings()
        var dnd = false
        var foreground = true
        val backend = FakeWorldHapticBackend()
        val engine = WorldHapticEngine(
            backend = backend,
            settingsProvider = { settings },
            doNotDisturbProvider = { dnd },
            isAppInForeground = { foreground },
            clockMs = { nowMs },
        )

        foreground = false
        assertEquals(WorldHapticDispatchResult.SUPPRESSED_BACKGROUND, engine.dispatch(WorldHapticEvent.TeleportStart))
        foreground = true

        dnd = true
        assertEquals(WorldHapticDispatchResult.SUPPRESSED_DO_NOT_DISTURB, engine.dispatch(WorldHapticEvent.TeleportStart))
        dnd = false

        settings = WorldHapticSettings(masterHapticsEnabled = false)
        assertEquals(WorldHapticDispatchResult.SUPPRESSED_SETTINGS, engine.dispatch(WorldHapticEvent.TeleportStart))

        settings = WorldHapticSettings(worldHapticsEnabled = false)
        assertEquals(WorldHapticDispatchResult.SUPPRESSED_SETTINGS, engine.dispatch(WorldHapticEvent.TeleportStart))

        settings = WorldHapticSettings(quietMode = true)
        assertEquals(WorldHapticDispatchResult.SUPPRESSED_SETTINGS, engine.dispatch(WorldHapticEvent.TeleportStart))

        settings = WorldHapticSettings(intensityScale = 0f)
        assertEquals(WorldHapticDispatchResult.SUPPRESSED_SETTINGS, engine.dispatch(WorldHapticEvent.TeleportStart))

        settings = WorldHapticSettings()
        backend.systemHapticsEnabled = false
        assertEquals(WorldHapticDispatchResult.SUPPRESSED_SYSTEM_HAPTICS, engine.dispatch(WorldHapticEvent.TeleportStart))

        backend.systemHapticsEnabled = true
        assertEquals(WorldHapticDispatchResult.PLAYED_PHONE_COMPOSITION, engine.dispatch(WorldHapticEvent.TeleportStart))
    }

    @Test
    fun worldInputTracksActivePhysicalGamepadAndLifecycleHooksCancelRumble() {
        val connectedNames = mutableListOf("Xbox Wireless Controller")
        val connectedIds = mutableListOf(7)
        val input = WorldInputController(
            connectedGamepadsProvider = { connectedNames.toList() },
            connectedGamepadIdsProvider = { connectedIds.toList() },
        )
        input.worldActive = true
        assertNull(input.activeGamepadDeviceId.value)

        // Analog stick motion records active gamepad ID 7.
        assertTrue(input.dispatchMotionDirect(rawLeftY = -0.8f, gamepadDeviceId = 7))
        assertEquals(7, input.activeGamepadDeviceId.value)

        // Gamepad button press from a second controller updates active ID to 9.
        connectedIds += 9
        assertTrue(input.dispatchKeyDirect(KeyEvent.KEYCODE_BUTTON_A, down = true, isGamepad = true, gamepadDeviceId = 9))
        assertEquals(9, input.activeGamepadDeviceId.value)

        val backend = FakeWorldHapticBackend(
            sdkInt = Build.VERSION_CODES.S,
            gamepadVibrators = mutableMapOf(9 to intArrayOf(0, 1)),
        )
        val engine = WorldHapticEngine(
            backend = backend,
            settingsProvider = { WorldHapticSettings() },
            activeGamepadIdProvider = { input.activeGamepadDeviceId.value },
        )
        assertEquals(WorldHapticDispatchResult.PLAYED_GAMEPAD, engine.dispatch(WorldHapticEvent.FlightLanding))

        // Focus loss & pause cancel active phone + gamepad haptics.
        handleWindowFocusChanged(hasFocus = false, worldInput = input, worldHaptics = engine)
        assertEquals(1, backend.phoneCancelCount)
        assertTrue(9 in backend.cancelledGamepads)

        handleActivityPaused(worldInput = input, worldHaptics = engine)
        assertEquals(2, backend.phoneCancelCount)

        // Removing device 9 cancels rumble on device 9 and clears activeGamepadDeviceId.
        connectedIds.remove(9)
        handleInputDeviceRemoved(worldInput = input, deviceId = 9, worldHaptics = engine)
        assertNull(input.activeGamepadDeviceId.value)
        assertTrue(backend.cancelledGamepads.count { it == 9 } >= 2)
    }

    @Test
    fun sessionBridgeMapsAllWorldStreamsWithoutReplayingHistory() {
        var nowMs = 10_000L
        val backend = FakeWorldHapticBackend()
        val engine = WorldHapticEngine(
            backend = backend,
            settingsProvider = { WorldHapticSettings() },
            clockMs = { nowMs },
            maxBurstEvents = 20,
        )

        val connectionState = MutableStateFlow(ConnectionState.CONNECTED)
        val meanCollisions = MutableStateFlow(
            listOf(
                MeanCollisionEvent(
                    id = 1L,
                    perpetratorId = UUID.randomUUID(),
                    perpetratorName = "Old Bump",
                    timeSeconds = 1L,
                    magnitude = 2f,
                    type = MeanCollisionType.BUMP,
                    rawType = 1,
                    receivedAtMs = 1L,
                ),
            ),
        )
        val teleportSession = MutableStateFlow<TeleportSessionState?>(null)
        val paymentNotices = MutableStateFlow(
            listOf(
                PaymentNotice(
                    id = 1L,
                    direction = PaymentDirection.OUTGOING,
                    status = PaymentStatus.CONFIRMED,
                    targetId = null,
                    targetName = "Old Payee",
                    isResident = true,
                    amount = 10,
                    timestampMs = 1L,
                ),
            ),
        )
        val isSeated = MutableStateFlow(false)
        val isFlying = MutableStateFlow(false)
        val doNotDisturb = MutableStateFlow(false)

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val bridge = WorldHapticSessionBridge(
            scope = scope,
            engine = engine,
            connectionState = connectionState,
            meanCollisions = meanCollisions,
            teleportSession = teleportSession,
            paymentNotices = paymentNotices,
            isSeated = isSeated,
            isFlying = isFlying,
            doNotDisturb = doNotDisturb,
        )
        try {
            bridge.start()
            // Initial history must not replay.
            assertEquals(0, backend.playedCompositions.size)

            // 1. New MeanCollisionAlert
            nowMs += 300L
            meanCollisions.value = listOf(
                MeanCollisionEvent(
                    id = 2L,
                    perpetratorId = UUID.randomUUID(),
                    perpetratorName = "Bumper",
                    timeSeconds = 2L,
                    magnitude = 7f,
                    type = MeanCollisionType.PUSH_OBJECT,
                    rawType = 2,
                    receivedAtMs = 2L,
                ),
            ) + meanCollisions.value
            assertEquals(1, backend.playedCompositions.size)

            // 2. Teleport start -> finish -> new attempt failed
            nowMs += 300L
            teleportSession.value = TeleportSessionState(
                destination = "Sandbox",
                phase = TeleportPhase.INITIATING,
                attemptId = 10L,
            )
            assertEquals(2, backend.playedCompositions.size)

            nowMs += 300L
            teleportSession.value = TeleportSessionState(
                destination = "Sandbox",
                phase = TeleportPhase.COMPLETED,
                attemptId = 10L,
            )
            assertEquals(3, backend.playedCompositions.size)

            nowMs += 300L
            teleportSession.value = TeleportSessionState(
                destination = "OfflineRegion",
                phase = TeleportPhase.FAILED,
                attemptId = 11L,
            )
            assertEquals(4, backend.playedCompositions.size)
            assertNotEquals(backend.playedCompositions[2], backend.playedCompositions[3])

            // 3. Confirmed L$ payment
            nowMs += 300L
            paymentNotices.value = listOf(
                PaymentNotice(
                    id = 2L,
                    direction = PaymentDirection.OUTGOING,
                    status = PaymentStatus.CONFIRMED,
                    targetId = null,
                    targetName = "Merchant",
                    isResident = false,
                    amount = 250,
                    timestampMs = 2L,
                ),
            ) + paymentNotices.value
            assertEquals(5, backend.playedCompositions.size)

            // 4. Sit transition
            nowMs += 300L
            isSeated.value = true
            assertEquals(6, backend.playedCompositions.size)
            nowMs += 300L
            isSeated.value = false
            assertEquals(7, backend.playedCompositions.size)

            // 5. Flight takeoff (no landing haptic) -> landing (fires FlightLanding)
            nowMs += 300L
            isFlying.value = true
            assertEquals(7, backend.playedCompositions.size)
            nowMs += 300L
            isFlying.value = false
            assertEquals(8, backend.playedCompositions.size)

            // 6. Do Not Disturb activation cancels immediately
            assertEquals(0, backend.phoneCancelCount)
            doNotDisturb.value = true
            assertEquals(1, backend.phoneCancelCount)
        } finally {
            bridge.stop()
            scope.cancel()
        }
    }

    @Test
    fun worldHapticsFallsBackToPhoneWhenGamepadIsIdleOrUserSwitchesToTouchOrKeyboard() {
        var nowMs = 5_000L
        val connectedNames = listOf("DualSense Wireless Controller")
        val connectedIds = listOf(11)
        val input = WorldInputController(
            clockMs = { nowMs },
            connectedGamepadsProvider = { connectedNames },
            connectedGamepadIdsProvider = { connectedIds },
        )
        input.worldActive = true
        input.viewportFocused = true
        input.refreshConnectedGamepads()

        val backend = FakeWorldHapticBackend(
            sdkInt = Build.VERSION_CODES.S,
            gamepadVibrators = mutableMapOf(11 to intArrayOf(0, 1)),
        )
        val engine = WorldHapticEngine(
            backend = backend,
            settingsProvider = { WorldHapticSettings(gamepadRumbleEnabled = true) },
            activeGamepadIdProvider = { input.activeGamepadIdForHaptics() },
            clockMs = { nowMs },
            maxBurstEvents = 20,
        )

        // Active gamepad input routes haptics to the controller.
        assertTrue(input.dispatchMotionDirect(rawLeftY = -0.8f, gamepadDeviceId = 11))
        assertEquals(WorldHapticDispatchResult.PLAYED_GAMEPAD, engine.dispatch(WorldHapticEvent.FlightLanding))
        assertEquals(1, backend.playedGamepadRumbles.size)
        assertEquals(0, backend.playedCompositions.size)

        // Non-ACTION_DOWN or non-touchscreen events must not disrupt gamepad haptic routing.
        nowMs += 400L
        handleActivityTouchEvent(MotionEvent.ACTION_MOVE, InputDevice.SOURCE_TOUCHSCREEN, input)
        handleActivityTouchEvent(MotionEvent.ACTION_DOWN, InputDevice.SOURCE_JOYSTICK, input)
        handleActivityTouchEvent(MotionEvent.ACTION_DOWN, InputDevice.SOURCE_MOUSE, input)
        assertEquals(WorldHapticDispatchResult.PLAYED_GAMEPAD, engine.dispatch(WorldHapticEvent.TeleportFinish))
        assertEquals(2, backend.playedGamepadRumbles.size)
        assertEquals(0, backend.playedCompositions.size)

        // Touchscreen ACTION_DOWN switches to phone playback without cancelling in-flight gamepad rumble.
        nowMs += 400L
        handleActivityTouchEvent(MotionEvent.ACTION_DOWN, InputDevice.SOURCE_TOUCHSCREEN, input)
        assertTrue(backend.cancelledGamepads.isEmpty())
        assertEquals(
            WorldHapticDispatchResult.PLAYED_PHONE_COMPOSITION,
            engine.dispatch(WorldHapticEvent.SitTransition(seated = true)),
        )
        assertEquals(1, backend.playedCompositions.size)
        assertEquals(11, input.activeGamepadDeviceId.value)

        // Picking up the gamepad again resumes gamepad rumble immediately.
        nowMs += 400L
        assertTrue(input.dispatchKeyDirect(KeyEvent.KEYCODE_BUTTON_A, down = true, isGamepad = true, gamepadDeviceId = 11))
        assertEquals(WorldHapticDispatchResult.PLAYED_GAMEPAD, engine.dispatch(WorldHapticEvent.PaymentConfirmed(100)))
        assertEquals(3, backend.playedGamepadRumbles.size)

        // Switching to a hardware keyboard immediately falls back to phone playback.
        nowMs += 400L
        assertTrue(input.dispatchKeyDirect(KeyEvent.KEYCODE_W, down = true))
        assertEquals(
            WorldHapticDispatchResult.PLAYED_PHONE_COMPOSITION,
            engine.dispatch(WorldHapticEvent.CollisionImpact(4f, MeanCollisionType.BUMP)),
        )
        assertEquals(2, backend.playedCompositions.size)

        // Resuming gamepad input then letting the controller sit idle past the recency timeout falls back to phone.
        nowMs += 400L
        assertTrue(input.dispatchMotionDirect(rawLeftY = -0.6f, gamepadDeviceId = 11))
        assertEquals(WorldHapticDispatchResult.PLAYED_GAMEPAD, engine.dispatch(WorldHapticEvent.TeleportStart))
        assertEquals(4, backend.playedGamepadRumbles.size)

        nowMs += WorldInputController.HARDWARE_ACTIVE_TIMEOUT_MS
        assertEquals(
            WorldHapticDispatchResult.PLAYED_PHONE_COMPOSITION,
            engine.dispatch(WorldHapticEvent.FlightLanding),
        )
        assertEquals(3, backend.playedCompositions.size)
        assertEquals(connectedNames, input.connectedGamepads.value)
    }
}
