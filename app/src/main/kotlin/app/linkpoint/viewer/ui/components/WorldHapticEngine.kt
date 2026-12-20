package app.linkpoint.viewer.ui.components

import android.content.Context
import android.os.Build
import android.os.CombinedVibration
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.Settings
import android.view.InputDevice
import androidx.annotation.RequiresApi
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.model.MeanCollisionEvent
import app.linkpoint.core.model.MeanCollisionType
import app.linkpoint.core.model.PaymentNotice
import app.linkpoint.core.model.PaymentStatus
import app.linkpoint.core.model.TeleportPhase
import app.linkpoint.core.model.TeleportSessionState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * Typed catalog of Second Life world events that produce textured phone LRA waveforms
 * and dual-motor Bluetooth gamepad rumble via [WorldHapticEngine].
 *
 * Kept strictly independent from UI [LinkpointHaptics] (`View.performHapticFeedback()`)
 * and external Lovense Bluetooth toy dispatch.
 */
sealed class WorldHapticEvent {
    abstract val bucket: WorldHapticBucket

    /** Simulator `MeanCollisionAlert` bump, push, or physical object impact. */
    data class CollisionImpact(
        val magnitude: Float,
        val type: MeanCollisionType = MeanCollisionType.UNKNOWN,
    ) : WorldHapticEvent() {
        override val bucket: WorldHapticBucket = WorldHapticBucket.COLLISION
    }

    /** Teleport transition initiated (`TeleportStart` / active attempt started). */
    data object TeleportStart : WorldHapticEvent() {
        override val bucket: WorldHapticBucket = WorldHapticBucket.TELEPORT_START
    }

    /** Teleport completed (`TeleportFinish`). */
    data object TeleportFinish : WorldHapticEvent() {
        override val bucket: WorldHapticBucket = WorldHapticBucket.TELEPORT_FINISH
    }

    /** Teleport failed or rejected (`TeleportFailed`). */
    data object TeleportFailed : WorldHapticEvent() {
        override val bucket: WorldHapticBucket = WorldHapticBucket.TELEPORT_FAILED
    }

    /** Confirmed outgoing or received L$ payment (`MoneyBalanceReply`). */
    data class PaymentConfirmed(
        val amount: Int = 0,
    ) : WorldHapticEvent() {
        override val bucket: WorldHapticBucket = WorldHapticBucket.PAYMENT_CONFIRMED
    }

    /** Avatar transitioned between standing and seated. */
    data class SitTransition(
        val seated: Boolean,
    ) : WorldHapticEvent() {
        override val bucket: WorldHapticBucket = WorldHapticBucket.SIT_TRANSITION
    }

    /** Avatar landed from flight (`isFlying` transitioned from `true` to `false`). */
    data object FlightLanding : WorldHapticEvent() {
        override val bucket: WorldHapticBucket = WorldHapticBucket.FLIGHT_LANDING
    }

    /** User grabbed or selected a 3D viewport gizmo axis handle or avatar joint pin. */
    data object GizmoAxisSelect : WorldHapticEvent() {
        override val bucket: WorldHapticBucket = WorldHapticBucket.GIZMO_AXIS_SELECT
    }

    /** User crossed a snap increment or zero-degree detent while dragging a 3D gizmo handle. */
    data class GizmoSnapDetent(
        val isZeroCrossing: Boolean = false,
    ) : WorldHapticEvent() {
        override val bucket: WorldHapticBucket = WorldHapticBucket.GIZMO_SNAP_DETENT
    }
}

/** Cooldown bucket for per-event throttling in [WorldHapticEngine]. */
enum class WorldHapticBucket(val defaultCooldownMs: Long) {
    COLLISION(140L),
    TELEPORT_START(250L),
    TELEPORT_FINISH(250L),
    TELEPORT_FAILED(250L),
    PAYMENT_CONFIRMED(200L),
    SIT_TRANSITION(180L),
    FLIGHT_LANDING(220L),
    GIZMO_AXIS_SELECT(60L),
    GIZMO_SNAP_DETENT(35L),
}

/**
 * Persistent user settings governing [WorldHapticEngine] output.
 */
data class WorldHapticSettings(
    val masterHapticsEnabled: Boolean = true,
    val worldHapticsEnabled: Boolean = true,
    val gamepadRumbleEnabled: Boolean = true,
    val intensityScale: Float = DEFAULT_INTENSITY,
    val quietMode: Boolean = false,
) {
    /**
     * Effective amplitude multiplier in `[0f, 1f]`. Returns `0f` whenever master haptics
     * or world haptics are disabled, quiet mode is active, or intensity is zero.
     */
    fun effectiveIntensity(): Float {
        if (!masterHapticsEnabled || !worldHapticsEnabled || quietMode) return 0f
        return intensityScale.coerceIn(0f, 1f)
    }

    companion object {
        const val DEFAULT_INTENSITY: Float = 0.8f
    }
}

/**
 * ABI-frozen `VibrationEffect.Composition.PRIMITIVE_*` constants (API 30+) so pattern
 * synthesis stays pure and JVM-testable without Android framework dependencies.
 */
enum class HapticPrimitive(val androidId: Int) {
    CLICK(1),
    THUD(2),
    SPIN(3),
    QUICK_RISE(4),
    SLOW_RISE(5),
    QUICK_FALL(6),
    TICK(7),
}

/** Single primitive step inside a `VibrationEffect.Composition`. */
data class PrimitiveStep(
    val primitive: HapticPrimitive,
    val scale: Float,
    val delayMs: Int = 0,
)

/** Amplitude-modulated waveform pattern for API 29+ vibrators with amplitude control. */
data class WaveformPattern(
    val timingsMs: LongArray,
    val amplitudes: IntArray,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is WaveformPattern) return false
        return timingsMs.contentEquals(other.timingsMs) && amplitudes.contentEquals(other.amplitudes)
    }

    override fun hashCode(): Int = 31 * timingsMs.contentHashCode() + amplitudes.contentHashCode()
}

/** Simple one-shot fallback pulse for actuators without amplitude or primitive support. */
data class OneShotPulse(
    val durationMs: Long,
    val amplitude: Int,
)

/** Dual-motor rumble pattern: low-frequency heavy motor + high-frequency light motor. */
data class GamepadRumblePattern(
    val heavyMotor: WaveformPattern,
    val lightMotor: WaveformPattern,
)

/** Full synthesized tactile pattern across composition, waveform, one-shot, and gamepad targets. */
data class SynthesizedWorldPattern(
    val primitives: List<PrimitiveStep>,
    val waveform: WaveformPattern,
    val oneShot: OneShotPulse,
    val gamepadRumble: GamepadRumblePattern,
)

/** Selected phone playback mode based on SDK version and hardware capabilities. */
enum class PhoneHapticMode {
    COMPOSITION,
    WAVEFORM,
    ONE_SHOT,
    NONE,
}

/** Outcome of a [WorldHapticEngine.dispatch] call. */
enum class WorldHapticDispatchResult {
    PLAYED_GAMEPAD,
    PLAYED_PHONE_COMPOSITION,
    PLAYED_PHONE_WAVEFORM,
    PLAYED_PHONE_ONE_SHOT,
    SUPPRESSED_SETTINGS,
    SUPPRESSED_DO_NOT_DISTURB,
    SUPPRESSED_BACKGROUND,
    SUPPRESSED_SYSTEM_HAPTICS,
    THROTTLED_COOLDOWN,
    THROTTLED_BURST,
    NO_ACTUATOR,
}

/**
 * Hardware abstraction behind [WorldHapticEngine] for phone LRA and Bluetooth gamepad
 * `VibratorManager` dispatch, allowing pure-JVM unit testing without physical hardware.
 */
interface WorldHapticBackend {
    val sdkInt: Int

    fun isSystemHapticsEnabled(): Boolean

    fun hasPhoneVibrator(): Boolean

    fun hasPhoneAmplitudeControl(): Boolean

    fun arePhonePrimitivesSupported(primitives: List<HapticPrimitive>): Boolean

    fun playPhoneComposition(steps: List<PrimitiveStep>): Boolean

    fun playPhoneWaveform(pattern: WaveformPattern): Boolean

    fun playPhoneOneShot(pulse: OneShotPulse): Boolean

    fun cancelPhone()

    fun queryGamepadVibratorIds(deviceId: Int): IntArray

    fun playGamepadRumble(
        deviceId: Int,
        vibratorIds: IntArray,
        rumble: GamepadRumblePattern,
    ): Boolean

    fun cancelGamepad(deviceId: Int)
}

/**
 * Unified haptic engine routing Second Life world events to textured phone LRA waveforms
 * (`VibrationEffect.Composition` on API 30+, graceful `createWaveform` / `createOneShot`
 * fallback on API 29 or non-primitive motors) and dual-motor Bluetooth gamepad rumble
 * (`InputDevice.getVibratorManager()` + `CombinedVibration` on API 31+).
 */
class WorldHapticEngine(
    private val backend: WorldHapticBackend,
    private val settingsProvider: () -> WorldHapticSettings,
    private val doNotDisturbProvider: () -> Boolean = { false },
    private val activeGamepadIdProvider: () -> Int? = { null },
    private val isAppInForeground: () -> Boolean = { true },
    private val clockMs: () -> Long = System::currentTimeMillis,
    private val maxBurstEvents: Int = DEFAULT_MAX_BURST_EVENTS,
    private val burstWindowMs: Long = DEFAULT_BURST_WINDOW_MS,
) {
    private val lock = Any()
    private val lastBucketDispatchMs = HashMap<WorldHapticBucket, Long>()
    private val recentDispatchTimestamps = ArrayDeque<Long>()

    @Volatile private var lastRumbledGamepadId: Int? = null

    /**
     * Synthesizes and dispatches tactile feedback for [event], enforcing user settings,
     * Do Not Disturb, foreground state, system haptic toggles, per-event cooldowns,
     * burst rate limits, and active-gamepad routing with phone fallback.
     */
    fun dispatch(event: WorldHapticEvent): WorldHapticDispatchResult {
        if (!isAppInForeground()) return WorldHapticDispatchResult.SUPPRESSED_BACKGROUND
        if (doNotDisturbProvider()) return WorldHapticDispatchResult.SUPPRESSED_DO_NOT_DISTURB

        val settings = settingsProvider()
        val effectiveIntensity = settings.effectiveIntensity()
        if (effectiveIntensity <= 0f) return WorldHapticDispatchResult.SUPPRESSED_SETTINGS
        if (!backend.isSystemHapticsEnabled()) return WorldHapticDispatchResult.SUPPRESSED_SYSTEM_HAPTICS

        val nowMs = clockMs()
        synchronized(lock) {
            val lastForBucket = lastBucketDispatchMs[event.bucket]
            if (lastForBucket != null && (nowMs - lastForBucket) < event.bucket.defaultCooldownMs) {
                return WorldHapticDispatchResult.THROTTLED_COOLDOWN
            }
            while (recentDispatchTimestamps.isNotEmpty() &&
                (nowMs - recentDispatchTimestamps.first()) >= burstWindowMs
            ) {
                val _ = recentDispatchTimestamps.removeFirst()
            }
            if (recentDispatchTimestamps.size >= maxBurstEvents) {
                return WorldHapticDispatchResult.THROTTLED_BURST
            }
            lastBucketDispatchMs[event.bucket] = nowMs
            recentDispatchTimestamps.addLast(nowMs)
        }

        val pattern = synthesizePattern(event, effectiveIntensity)

        // Route dual-motor rumble to the most recently active physical gamepad on API 31+
        // when enabled and the controller exposes at least one vibrator; otherwise fall back to phone.
        if (settings.gamepadRumbleEnabled && backend.sdkInt >= Build.VERSION_CODES.S) {
            val gamepadId = activeGamepadIdProvider()
            if (gamepadId != null) {
                val vibratorIds = backend.queryGamepadVibratorIds(gamepadId)
                if (vibratorIds.isNotEmpty()) {
                    val played = backend.playGamepadRumble(gamepadId, vibratorIds, pattern.gamepadRumble)
                    if (played) {
                        lastRumbledGamepadId = gamepadId
                        return WorldHapticDispatchResult.PLAYED_GAMEPAD
                    }
                }
            }
        }

        val supportsPrimitives = backend.sdkInt >= Build.VERSION_CODES.R &&
            pattern.primitives.isNotEmpty() &&
            backend.arePhonePrimitivesSupported(pattern.primitives.map { it.primitive }.distinct())

        val mode = resolvePhoneHapticMode(
            sdkInt = backend.sdkInt,
            hasVibrator = backend.hasPhoneVibrator(),
            hasAmplitudeControl = backend.hasPhoneAmplitudeControl(),
            supportsAllPrimitives = supportsPrimitives,
        )

        return when (mode) {
            PhoneHapticMode.COMPOSITION -> {
                if (backend.playPhoneComposition(pattern.primitives)) {
                    WorldHapticDispatchResult.PLAYED_PHONE_COMPOSITION
                } else if (backend.hasPhoneAmplitudeControl() && backend.playPhoneWaveform(pattern.waveform)) {
                    WorldHapticDispatchResult.PLAYED_PHONE_WAVEFORM
                } else if (backend.playPhoneOneShot(pattern.oneShot)) {
                    WorldHapticDispatchResult.PLAYED_PHONE_ONE_SHOT
                } else {
                    WorldHapticDispatchResult.NO_ACTUATOR
                }
            }

            PhoneHapticMode.WAVEFORM -> {
                if (backend.playPhoneWaveform(pattern.waveform)) {
                    WorldHapticDispatchResult.PLAYED_PHONE_WAVEFORM
                } else if (backend.playPhoneOneShot(pattern.oneShot)) {
                    WorldHapticDispatchResult.PLAYED_PHONE_ONE_SHOT
                } else {
                    WorldHapticDispatchResult.NO_ACTUATOR
                }
            }

            PhoneHapticMode.ONE_SHOT -> {
                if (backend.playPhoneOneShot(pattern.oneShot)) {
                    WorldHapticDispatchResult.PLAYED_PHONE_ONE_SHOT
                } else {
                    WorldHapticDispatchResult.NO_ACTUATOR
                }
            }

            PhoneHapticMode.NONE -> WorldHapticDispatchResult.NO_ACTUATOR
        }
    }

    /** Immediately cancels active vibrations on the phone and any active/recently-rumbled gamepad. */
    fun cancelAll() {
        backend.cancelPhone()
        val lastPad = lastRumbledGamepadId
        lastRumbledGamepadId = null
        val currentPad = activeGamepadIdProvider()
        if (lastPad != null) {
            backend.cancelGamepad(lastPad)
        }
        if (currentPad != null && currentPad != lastPad) {
            backend.cancelGamepad(currentPad)
        }
    }

    /** Immediately cancels active rumble on a specific gamepad [deviceId] (for example on disconnect). */
    fun cancelGamepad(deviceId: Int) {
        if (lastRumbledGamepadId == deviceId) {
            lastRumbledGamepadId = null
        }
        backend.cancelGamepad(deviceId)
    }

    companion object {
        const val DEFAULT_MAX_BURST_EVENTS: Int = 5
        const val DEFAULT_BURST_WINDOW_MS: Long = 1_000L

        /**
         * Resolves the richest supported phone haptic playback mode for [sdkInt] and hardware capabilities.
         */
        fun resolvePhoneHapticMode(
            sdkInt: Int,
            hasVibrator: Boolean,
            hasAmplitudeControl: Boolean,
            supportsAllPrimitives: Boolean,
        ): PhoneHapticMode {
            if (!hasVibrator) return PhoneHapticMode.NONE
            if (sdkInt >= Build.VERSION_CODES.R && supportsAllPrimitives) {
                return PhoneHapticMode.COMPOSITION
            }
            if (hasAmplitudeControl) {
                return PhoneHapticMode.WAVEFORM
            }
            return PhoneHapticMode.ONE_SHOT
        }

        /**
         * Normalizes a Second Life `MeanCollisionAlert` magnitude into `[0.25f, 1.0f]`
         * with a slight weight boost for heavy physical/push impacts vs light bumps.
         */
        fun normalizeCollisionMagnitude(
            magnitude: Float,
            type: MeanCollisionType = MeanCollisionType.UNKNOWN,
        ): Float {
            val safeMag = if (magnitude.isFinite()) magnitude.coerceAtLeast(0f) else 0f
            val base = (0.25f + (safeMag / 10f) * 0.75f).coerceIn(0.25f, 1f)
            val typeWeight = when (type) {
                MeanCollisionType.PUSH_OBJECT,
                MeanCollisionType.PHYSICAL_OBJECT,
                -> 1.0f

                MeanCollisionType.SCRIPTED_OBJECT,
                MeanCollisionType.SELECTED_OBJECT,
                -> 0.92f

                MeanCollisionType.BUMP,
                MeanCollisionType.NONE,
                MeanCollisionType.UNKNOWN,
                -> 0.85f
            }
            return (base * typeWeight).coerceIn(0.2f, 1f)
        }

        /**
         * Pure-Kotlin pattern synthesis mapping each [WorldHapticEvent] and [intensityScale]
         * (`0f..1f`) into distinct composition primitives, amplitude waveforms, one-shot pulses,
         * and dual-motor gamepad rumble curves.
         */
        fun synthesizePattern(
            event: WorldHapticEvent,
            intensityScale: Float,
        ): SynthesizedWorldPattern {
            val gain = intensityScale.coerceIn(0f, 1f)
            return when (event) {
                is WorldHapticEvent.CollisionImpact -> {
                    val mag = normalizeCollisionMagnitude(event.magnitude, event.type)
                    val s = (mag * gain).coerceIn(0.08f, 1f)
                    val primaryAmp = toAmplitude(s)
                    val tailAmp = toAmplitude(s * 0.45f)
                    val heavyAmp = toAmplitude((s * 1.05f).coerceAtMost(1f))
                    val lightAmp = toAmplitude(s * 0.75f)
                    val impactMs = (24L + (mag * 36f).roundToInt()).coerceIn(24L, 65L)
                    SynthesizedWorldPattern(
                        primitives = listOf(
                            PrimitiveStep(HapticPrimitive.THUD, scale = s, delayMs = 0),
                            PrimitiveStep(HapticPrimitive.TICK, scale = (s * 0.55f).coerceIn(0.05f, 1f), delayMs = 28),
                        ),
                        waveform = WaveformPattern(
                            timingsMs = longArrayOf(0L, impactMs, 24L, 18L),
                            amplitudes = intArrayOf(0, primaryAmp, 0, tailAmp),
                        ),
                        oneShot = OneShotPulse(durationMs = impactMs, amplitude = primaryAmp),
                        gamepadRumble = GamepadRumblePattern(
                            heavyMotor = WaveformPattern(
                                timingsMs = longArrayOf(0L, impactMs + 35L, 25L, 30L),
                                amplitudes = intArrayOf(0, heavyAmp, 0, toAmplitude(s * 0.35f)),
                            ),
                            lightMotor = WaveformPattern(
                                timingsMs = longArrayOf(0L, 28L, 20L, 22L),
                                amplitudes = intArrayOf(0, lightAmp, 0, toAmplitude(s * 0.5f)),
                            ),
                        ),
                    )
                }

                WorldHapticEvent.TeleportStart -> {
                    val s = (0.72f * gain).coerceIn(0.08f, 1f)
                    SynthesizedWorldPattern(
                        primitives = listOf(
                            PrimitiveStep(HapticPrimitive.QUICK_RISE, scale = s, delayMs = 0),
                            PrimitiveStep(HapticPrimitive.TICK, scale = (s * 0.8f).coerceIn(0.05f, 1f), delayMs = 40),
                        ),
                        waveform = WaveformPattern(
                            timingsMs = longArrayOf(0L, 25L, 25L, 35L),
                            amplitudes = intArrayOf(0, toAmplitude(s * 0.55f), toAmplitude(s * 0.8f), toAmplitude(s)),
                        ),
                        oneShot = OneShotPulse(durationMs = 45L, amplitude = toAmplitude(s)),
                        gamepadRumble = GamepadRumblePattern(
                            heavyMotor = WaveformPattern(
                                timingsMs = longArrayOf(0L, 60L, 40L),
                                amplitudes = intArrayOf(0, toAmplitude(s * 0.45f), toAmplitude(s * 0.7f)),
                            ),
                            lightMotor = WaveformPattern(
                                timingsMs = longArrayOf(0L, 35L, 20L, 45L),
                                amplitudes = intArrayOf(0, toAmplitude(s * 0.6f), 0, toAmplitude(s * 0.9f)),
                            ),
                        ),
                    )
                }

                WorldHapticEvent.TeleportFinish -> {
                    val s = (0.80f * gain).coerceIn(0.08f, 1f)
                    SynthesizedWorldPattern(
                        primitives = listOf(
                            PrimitiveStep(HapticPrimitive.SLOW_RISE, scale = (s * 0.75f).coerceIn(0.05f, 1f), delayMs = 0),
                            PrimitiveStep(HapticPrimitive.CLICK, scale = s, delayMs = 55),
                        ),
                        waveform = WaveformPattern(
                            timingsMs = longArrayOf(0L, 45L, 30L, 22L),
                            amplitudes = intArrayOf(0, toAmplitude(s * 0.65f), 0, toAmplitude(s)),
                        ),
                        oneShot = OneShotPulse(durationMs = 50L, amplitude = toAmplitude(s)),
                        gamepadRumble = GamepadRumblePattern(
                            heavyMotor = WaveformPattern(
                                timingsMs = longArrayOf(0L, 85L, 30L, 40L),
                                amplitudes = intArrayOf(0, toAmplitude(s * 0.65f), 0, toAmplitude(s * 0.4f)),
                            ),
                            lightMotor = WaveformPattern(
                                timingsMs = longArrayOf(0L, 40L, 45L, 35L),
                                amplitudes = intArrayOf(0, toAmplitude(s * 0.45f), 0, toAmplitude(s * 0.85f)),
                            ),
                        ),
                    )
                }

                WorldHapticEvent.TeleportFailed -> {
                    val s = (0.85f * gain).coerceIn(0.08f, 1f)
                    SynthesizedWorldPattern(
                        primitives = listOf(
                            PrimitiveStep(HapticPrimitive.QUICK_FALL, scale = s, delayMs = 0),
                            PrimitiveStep(HapticPrimitive.THUD, scale = s, delayMs = 65),
                        ),
                        waveform = WaveformPattern(
                            timingsMs = longArrayOf(0L, 35L, 45L, 45L),
                            amplitudes = intArrayOf(0, toAmplitude(s), 0, toAmplitude(s * 0.9f)),
                        ),
                        oneShot = OneShotPulse(durationMs = 70L, amplitude = toAmplitude(s)),
                        gamepadRumble = GamepadRumblePattern(
                            heavyMotor = WaveformPattern(
                                timingsMs = longArrayOf(0L, 55L, 55L, 65L),
                                amplitudes = intArrayOf(0, toAmplitude(s * 0.9f), 0, toAmplitude(s)),
                            ),
                            lightMotor = WaveformPattern(
                                timingsMs = longArrayOf(0L, 40L, 55L, 40L),
                                amplitudes = intArrayOf(0, toAmplitude(s * 0.7f), 0, toAmplitude(s * 0.7f)),
                            ),
                        ),
                    )
                }

                is WorldHapticEvent.PaymentConfirmed -> {
                    val amountBoost = when {
                        event.amount >= 1_000 -> 1.0f
                        event.amount >= 100 -> 0.85f
                        else -> 0.72f
                    }
                    val s = (amountBoost * gain).coerceIn(0.08f, 1f)
                    SynthesizedWorldPattern(
                        primitives = listOf(
                            PrimitiveStep(HapticPrimitive.CLICK, scale = (s * 0.8f).coerceIn(0.05f, 1f), delayMs = 0),
                            PrimitiveStep(HapticPrimitive.CLICK, scale = s, delayMs = 55),
                        ),
                        waveform = WaveformPattern(
                            timingsMs = longArrayOf(0L, 18L, 45L, 24L),
                            amplitudes = intArrayOf(0, toAmplitude(s * 0.75f), 0, toAmplitude(s)),
                        ),
                        oneShot = OneShotPulse(durationMs = 30L, amplitude = toAmplitude(s)),
                        gamepadRumble = GamepadRumblePattern(
                            heavyMotor = WaveformPattern(
                                timingsMs = longArrayOf(0L, 22L, 55L, 28L),
                                amplitudes = intArrayOf(0, toAmplitude(s * 0.35f), 0, toAmplitude(s * 0.45f)),
                            ),
                            lightMotor = WaveformPattern(
                                timingsMs = longArrayOf(0L, 26L, 50L, 34L),
                                amplitudes = intArrayOf(0, toAmplitude(s * 0.75f), 0, toAmplitude(s)),
                            ),
                        ),
                    )
                }

                is WorldHapticEvent.SitTransition -> {
                    val s = (0.55f * gain).coerceIn(0.08f, 1f)
                    if (event.seated) {
                        SynthesizedWorldPattern(
                            primitives = listOf(
                                PrimitiveStep(HapticPrimitive.THUD, scale = s, delayMs = 0),
                            ),
                            waveform = WaveformPattern(
                                timingsMs = longArrayOf(0L, 28L),
                                amplitudes = intArrayOf(0, toAmplitude(s)),
                            ),
                            oneShot = OneShotPulse(durationMs = 28L, amplitude = toAmplitude(s)),
                            gamepadRumble = GamepadRumblePattern(
                                heavyMotor = WaveformPattern(
                                    timingsMs = longArrayOf(0L, 42L),
                                    amplitudes = intArrayOf(0, toAmplitude(s * 0.7f)),
                                ),
                                lightMotor = WaveformPattern(
                                    timingsMs = longArrayOf(0L, 24L),
                                    amplitudes = intArrayOf(0, toAmplitude(s * 0.35f)),
                                ),
                            ),
                        )
                    } else {
                        SynthesizedWorldPattern(
                            primitives = listOf(
                                PrimitiveStep(HapticPrimitive.QUICK_RISE, scale = (s * 0.85f).coerceIn(0.05f, 1f), delayMs = 0),
                                PrimitiveStep(HapticPrimitive.TICK, scale = s, delayMs = 24),
                            ),
                            waveform = WaveformPattern(
                                timingsMs = longArrayOf(0L, 18L, 18L, 16L),
                                amplitudes = intArrayOf(0, toAmplitude(s * 0.65f), 0, toAmplitude(s)),
                            ),
                            oneShot = OneShotPulse(durationMs = 22L, amplitude = toAmplitude(s)),
                            gamepadRumble = GamepadRumblePattern(
                                heavyMotor = WaveformPattern(
                                    timingsMs = longArrayOf(0L, 26L),
                                    amplitudes = intArrayOf(0, toAmplitude(s * 0.45f)),
                                ),
                                lightMotor = WaveformPattern(
                                    timingsMs = longArrayOf(0L, 32L),
                                    amplitudes = intArrayOf(0, toAmplitude(s * 0.7f)),
                                ),
                            ),
                        )
                    }
                }

                WorldHapticEvent.FlightLanding -> {
                    val s = (0.78f * gain).coerceIn(0.08f, 1f)
                    SynthesizedWorldPattern(
                        primitives = listOf(
                            PrimitiveStep(HapticPrimitive.QUICK_FALL, scale = (s * 0.75f).coerceIn(0.05f, 1f), delayMs = 0),
                            PrimitiveStep(HapticPrimitive.THUD, scale = s, delayMs = 30),
                        ),
                        waveform = WaveformPattern(
                            timingsMs = longArrayOf(0L, 38L, 22L, 24L),
                            amplitudes = intArrayOf(0, toAmplitude(s), 0, toAmplitude(s * 0.45f)),
                        ),
                        oneShot = OneShotPulse(durationMs = 42L, amplitude = toAmplitude(s)),
                        gamepadRumble = GamepadRumblePattern(
                            heavyMotor = WaveformPattern(
                                timingsMs = longArrayOf(0L, 75L, 25L, 35L),
                                amplitudes = intArrayOf(0, toAmplitude(s * 0.95f), 0, toAmplitude(s * 0.35f)),
                            ),
                            lightMotor = WaveformPattern(
                                timingsMs = longArrayOf(0L, 35L),
                                amplitudes = intArrayOf(0, toAmplitude(s * 0.55f)),
                            ),
                        ),
                    )
                }

                WorldHapticEvent.GizmoAxisSelect -> {
                    val s = (0.65f * gain).coerceIn(0.08f, 1f)
                    SynthesizedWorldPattern(
                        primitives = listOf(
                            PrimitiveStep(HapticPrimitive.CLICK, scale = s, delayMs = 0),
                        ),
                        waveform = WaveformPattern(
                            timingsMs = longArrayOf(0L, 14L),
                            amplitudes = intArrayOf(0, toAmplitude(s)),
                        ),
                        oneShot = OneShotPulse(durationMs = 14L, amplitude = toAmplitude(s)),
                        gamepadRumble = GamepadRumblePattern(
                            heavyMotor = WaveformPattern(
                                timingsMs = longArrayOf(0L, 14L),
                                amplitudes = intArrayOf(0, toAmplitude(s * 0.25f)),
                            ),
                            lightMotor = WaveformPattern(
                                timingsMs = longArrayOf(0L, 18L),
                                amplitudes = intArrayOf(0, toAmplitude(s * 0.7f)),
                            ),
                        ),
                    )
                }

                is WorldHapticEvent.GizmoSnapDetent -> {
                    val base = if (event.isZeroCrossing) 0.72f else 0.45f
                    val s = (base * gain).coerceIn(0.08f, 1f)
                    val primitive = if (event.isZeroCrossing) HapticPrimitive.CLICK else HapticPrimitive.TICK
                    val pulseMs = if (event.isZeroCrossing) 14L else 9L
                    SynthesizedWorldPattern(
                        primitives = listOf(
                            PrimitiveStep(primitive, scale = s, delayMs = 0),
                        ),
                        waveform = WaveformPattern(
                            timingsMs = longArrayOf(0L, pulseMs),
                            amplitudes = intArrayOf(0, toAmplitude(s)),
                        ),
                        oneShot = OneShotPulse(durationMs = pulseMs, amplitude = toAmplitude(s)),
                        gamepadRumble = GamepadRumblePattern(
                            heavyMotor = WaveformPattern(
                                timingsMs = longArrayOf(0L, pulseMs),
                                amplitudes = intArrayOf(0, toAmplitude(s * 0.2f)),
                            ),
                            lightMotor = WaveformPattern(
                                timingsMs = longArrayOf(0L, pulseMs + 4L),
                                amplitudes = intArrayOf(0, toAmplitude(s * 0.6f)),
                            ),
                        ),
                    )
                }
            }
        }

        internal fun toAmplitude(scale: Float): Int = (scale.coerceIn(0f, 1f) * 255f).roundToInt().coerceIn(1, 255)
    }
}

/**
 * Android hardware implementation of [WorldHapticBackend] compatible with `minSdk = 29`
 * through `compileSdk = 37`, using explicit SDK guards for API 30 (`VibrationEffect.Composition`),
 * API 31 (`VibratorManager`, `InputDevice.getVibratorManager()`, `CombinedVibration`), and
 * API 33 (`VibrationAttributes`).
 */
class AndroidWorldHapticBackend(
    private val context: Context,
) : WorldHapticBackend {
    override val sdkInt: Int
        get() = Build.VERSION.SDK_INT

    private fun phoneVibrator(): Vibrator? = runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            context.getSystemService(VibratorManager::class.java)?.defaultVibrator
        } else {
            context.getSystemService(Vibrator::class.java)
        }
    }.getOrNull()

    override fun isSystemHapticsEnabled(): Boolean = runCatching {
        val resolver = context.contentResolver
        // Read stable AOSP keys directly to respect OS haptic/vibration toggles without
        // referencing deprecated Settings.System.HAPTIC_FEEDBACK_ENABLED on API 33+.
        val touchHapticsOn = Settings.System.getInt(resolver, "haptic_feedback_enabled", 1) != 0
        val masterVibrateOn = Settings.System.getInt(resolver, "vibrate_on", 1) != 0
        touchHapticsOn && masterVibrateOn
    }.getOrDefault(true)

    override fun hasPhoneVibrator(): Boolean = runCatching {
        phoneVibrator()?.hasVibrator() == true
    }.getOrDefault(false)

    override fun hasPhoneAmplitudeControl(): Boolean = runCatching {
        phoneVibrator()?.hasAmplitudeControl() == true
    }.getOrDefault(false)

    override fun arePhonePrimitivesSupported(primitives: List<HapticPrimitive>): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R || primitives.isEmpty()) return false
        val vibrator = phoneVibrator() ?: return false
        return runCatching {
            primitives.all { isPrimitiveSupportedApi30(vibrator, it) }
        }.getOrDefault(false)
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private fun isPrimitiveSupportedApi30(
        vibrator: Vibrator,
        primitive: HapticPrimitive,
    ): Boolean = when (primitive) {
        HapticPrimitive.CLICK -> vibrator.areAllPrimitivesSupported(VibrationEffect.Composition.PRIMITIVE_CLICK)

        HapticPrimitive.QUICK_RISE -> vibrator.areAllPrimitivesSupported(VibrationEffect.Composition.PRIMITIVE_QUICK_RISE)

        HapticPrimitive.SLOW_RISE -> vibrator.areAllPrimitivesSupported(VibrationEffect.Composition.PRIMITIVE_SLOW_RISE)

        HapticPrimitive.QUICK_FALL -> vibrator.areAllPrimitivesSupported(VibrationEffect.Composition.PRIMITIVE_QUICK_FALL)

        HapticPrimitive.TICK -> vibrator.areAllPrimitivesSupported(VibrationEffect.Composition.PRIMITIVE_TICK)

        HapticPrimitive.THUD,
        HapticPrimitive.SPIN,
        -> Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && isPrimitiveSupportedApi31(vibrator, primitive)
    }

    @RequiresApi(Build.VERSION_CODES.S)
    private fun isPrimitiveSupportedApi31(
        vibrator: Vibrator,
        primitive: HapticPrimitive,
    ): Boolean = when (primitive) {
        HapticPrimitive.THUD -> vibrator.areAllPrimitivesSupported(VibrationEffect.Composition.PRIMITIVE_THUD)
        HapticPrimitive.SPIN -> vibrator.areAllPrimitivesSupported(VibrationEffect.Composition.PRIMITIVE_SPIN)
        else -> false
    }

    override fun playPhoneComposition(steps: List<PrimitiveStep>): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R || steps.isEmpty()) return false
        val vibrator = phoneVibrator() ?: return false
        return runCatching {
            val composition = VibrationEffect.startComposition()
            for (step in steps) {
                addCompositionPrimitiveApi30(composition, step)
            }
            vibratePhone(vibrator, composition.compose())
            true
        }.getOrDefault(false)
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private fun addCompositionPrimitiveApi30(
        composition: VibrationEffect.Composition,
        step: PrimitiveStep,
    ) {
        val scale = step.scale.coerceIn(0f, 1f)
        val delayMs = step.delayMs.coerceAtLeast(0)
        val _ = when (step.primitive) {
            HapticPrimitive.CLICK -> composition.addPrimitive(VibrationEffect.Composition.PRIMITIVE_CLICK, scale, delayMs)

            HapticPrimitive.QUICK_RISE -> composition.addPrimitive(VibrationEffect.Composition.PRIMITIVE_QUICK_RISE, scale, delayMs)

            HapticPrimitive.SLOW_RISE -> composition.addPrimitive(VibrationEffect.Composition.PRIMITIVE_SLOW_RISE, scale, delayMs)

            HapticPrimitive.QUICK_FALL -> composition.addPrimitive(VibrationEffect.Composition.PRIMITIVE_QUICK_FALL, scale, delayMs)

            HapticPrimitive.TICK -> composition.addPrimitive(VibrationEffect.Composition.PRIMITIVE_TICK, scale, delayMs)

            HapticPrimitive.THUD,
            HapticPrimitive.SPIN,
            -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                addCompositionPrimitiveApi31(composition, step.primitive, scale, delayMs)
            } else {
                composition.addPrimitive(VibrationEffect.Composition.PRIMITIVE_CLICK, scale, delayMs)
            }
        }
    }

    @RequiresApi(Build.VERSION_CODES.S)
    private fun addCompositionPrimitiveApi31(
        composition: VibrationEffect.Composition,
        primitive: HapticPrimitive,
        scale: Float,
        delayMs: Int,
    ): VibrationEffect.Composition = when (primitive) {
        HapticPrimitive.THUD -> composition.addPrimitive(VibrationEffect.Composition.PRIMITIVE_THUD, scale, delayMs)
        HapticPrimitive.SPIN -> composition.addPrimitive(VibrationEffect.Composition.PRIMITIVE_SPIN, scale, delayMs)
        else -> composition
    }

    override fun playPhoneWaveform(pattern: WaveformPattern): Boolean {
        val vibrator = phoneVibrator() ?: return false
        return runCatching {
            val effect = VibrationEffect.createWaveform(pattern.timingsMs, pattern.amplitudes, -1)
            vibratePhone(vibrator, effect)
            true
        }.getOrDefault(false)
    }

    override fun playPhoneOneShot(pulse: OneShotPulse): Boolean {
        val vibrator = phoneVibrator() ?: return false
        return runCatching {
            val amplitude = if (vibrator.hasAmplitudeControl()) {
                pulse.amplitude.coerceIn(1, 255)
            } else {
                VibrationEffect.DEFAULT_AMPLITUDE
            }
            val effect = VibrationEffect.createOneShot(pulse.durationMs.coerceAtLeast(1L), amplitude)
            vibratePhone(vibrator, effect)
            true
        }.getOrDefault(false)
    }

    private fun vibratePhone(vibrator: Vibrator, effect: VibrationEffect) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val attrs = VibrationAttributes.Builder()
                .setUsage(VibrationAttributes.USAGE_TOUCH)
                .build()
            vibrator.vibrate(effect, attrs)
        } else {
            vibrator.vibrate(effect)
        }
    }

    override fun cancelPhone() {
        val _ = runCatching { phoneVibrator()?.cancel() }
    }

    override fun queryGamepadVibratorIds(deviceId: Int): IntArray {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || deviceId <= 0) return IntArray(0)
        return queryGamepadVibratorIdsApi31(deviceId)
    }

    @RequiresApi(Build.VERSION_CODES.S)
    private fun queryGamepadVibratorIdsApi31(deviceId: Int): IntArray = runCatching {
        val device = InputDevice.getDevice(deviceId) ?: return IntArray(0)
        device.vibratorManager.vibratorIds
    }.getOrDefault(IntArray(0))

    override fun playGamepadRumble(
        deviceId: Int,
        vibratorIds: IntArray,
        rumble: GamepadRumblePattern,
    ): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || deviceId <= 0 || vibratorIds.isEmpty()) {
            return false
        }
        return playGamepadRumbleApi31(deviceId, vibratorIds, rumble)
    }

    @RequiresApi(Build.VERSION_CODES.S)
    private fun playGamepadRumbleApi31(
        deviceId: Int,
        vibratorIds: IntArray,
        rumble: GamepadRumblePattern,
    ): Boolean = runCatching {
        val device = InputDevice.getDevice(deviceId) ?: return false
        val vibratorManager = device.vibratorManager
        val heavyEffect = VibrationEffect.createWaveform(
            rumble.heavyMotor.timingsMs,
            rumble.heavyMotor.amplitudes,
            -1,
        )
        val combined = if (vibratorIds.size >= 2) {
            val lightEffect = VibrationEffect.createWaveform(
                rumble.lightMotor.timingsMs,
                rumble.lightMotor.amplitudes,
                -1,
            )
            CombinedVibration.startParallel()
                .addVibrator(vibratorIds[0], heavyEffect)
                .addVibrator(vibratorIds[1], lightEffect)
                .combine()
        } else {
            CombinedVibration.createParallel(heavyEffect)
        }
        vibratorManager.vibrate(combined)
        true
    }.getOrDefault(false)

    override fun cancelGamepad(deviceId: Int) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || deviceId <= 0) return
        cancelGamepadApi31(deviceId)
    }

    @RequiresApi(Build.VERSION_CODES.S)
    private fun cancelGamepadApi31(deviceId: Int) {
        val _ = runCatching {
            InputDevice.getDevice(deviceId)?.vibratorManager?.cancel()
        }
    }
}

/**
 * Pure-Kotlin stream observer bridging [app.linkpoint.core.ViewerSession] state flows into
 * [WorldHapticEngine] events without replaying pre-existing history on attach.
 */
class WorldHapticSessionBridge(
    private val scope: CoroutineScope,
    private val engine: WorldHapticEngine,
    private val connectionState: StateFlow<ConnectionState>,
    private val meanCollisions: StateFlow<List<MeanCollisionEvent>>,
    private val teleportSession: StateFlow<TeleportSessionState?>,
    private val paymentNotices: StateFlow<List<PaymentNotice>>,
    private val isSeated: StateFlow<Boolean>,
    private val isFlying: StateFlow<Boolean>,
    private val doNotDisturb: StateFlow<Boolean>,
) {
    private val jobs = mutableListOf<Job>()

    fun start() {
        if (jobs.isNotEmpty()) return

        // 1. MeanCollisionAlert impacts
        jobs += scope.launch {
            var lastSeenId = meanCollisions.value.maxOfOrNull { it.id } ?: 0L
            meanCollisions.collect { list ->
                val newest = list.maxByOrNull { it.id }
                if (newest == null) {
                    lastSeenId = 0L
                    return@collect
                }
                if (newest.id > lastSeenId) {
                    lastSeenId = newest.id
                    val _ = engine.dispatch(
                        WorldHapticEvent.CollisionImpact(
                            magnitude = newest.magnitude,
                            type = newest.type,
                        ),
                    )
                }
            }
        }

        // 2. Teleport lifecycle (start, finish, failure)
        jobs += scope.launch {
            var startedAttemptId: Long? = teleportSession.value?.attemptId
            var lastPhase: TeleportPhase? = teleportSession.value?.phase
            teleportSession.collect { tp ->
                if (tp == null) {
                    lastPhase = null
                    return@collect
                }
                val isNewAttempt = tp.attemptId != startedAttemptId
                val phaseChanged = tp.phase != lastPhase || isNewAttempt
                if (!phaseChanged) return@collect

                when (tp.phase) {
                    TeleportPhase.INITIATING,
                    TeleportPhase.CONTACTING,
                    TeleportPhase.PREPARING,
                    TeleportPhase.ARRIVING,
                    -> {
                        if (isNewAttempt || lastPhase == null) {
                            startedAttemptId = tp.attemptId
                            val _ = engine.dispatch(WorldHapticEvent.TeleportStart)
                        }
                    }

                    TeleportPhase.COMPLETED -> {
                        startedAttemptId = tp.attemptId
                        val _ = engine.dispatch(WorldHapticEvent.TeleportFinish)
                    }

                    TeleportPhase.FAILED -> {
                        startedAttemptId = tp.attemptId
                        val _ = engine.dispatch(WorldHapticEvent.TeleportFailed)
                    }

                    TeleportPhase.CANCELLED -> {
                        startedAttemptId = tp.attemptId
                    }
                }
                lastPhase = tp.phase
            }
        }

        // 3. Confirmed L$ payment notices
        jobs += scope.launch {
            var lastSeenPaymentId = paymentNotices.value.maxOfOrNull { it.id } ?: 0L
            paymentNotices.collect { notices ->
                val newest = notices.maxByOrNull { it.id }
                if (newest == null) {
                    lastSeenPaymentId = 0L
                    return@collect
                }
                if (newest.id > lastSeenPaymentId) {
                    lastSeenPaymentId = newest.id
                    if (newest.status == PaymentStatus.CONFIRMED || newest.status == PaymentStatus.RECEIVED) {
                        val _ = engine.dispatch(WorldHapticEvent.PaymentConfirmed(amount = newest.amount))
                    }
                }
            }
        }

        // 4. Sit transitions
        jobs += scope.launch {
            var prevSeated = isSeated.value
            isSeated.collect { seated ->
                if (seated != prevSeated) {
                    prevSeated = seated
                    if (connectionState.value == ConnectionState.CONNECTED) {
                        val _ = engine.dispatch(WorldHapticEvent.SitTransition(seated = seated))
                    }
                }
            }
        }

        // 5. Flight landings (true -> false while connected and not sitting down)
        jobs += scope.launch {
            var prevFlying = isFlying.value
            isFlying.collect { flying ->
                val landed = prevFlying && !flying
                prevFlying = flying
                if (landed && connectionState.value == ConnectionState.CONNECTED && !isSeated.value) {
                    val _ = engine.dispatch(WorldHapticEvent.FlightLanding)
                }
            }
        }

        // 6. Do Not Disturb immediate cancellation
        jobs += scope.launch {
            var prevDnd = doNotDisturb.value
            doNotDisturb.collect { dnd ->
                if (dnd && !prevDnd) {
                    engine.cancelAll()
                }
                prevDnd = dnd
            }
        }
    }

    fun stop() {
        jobs.forEach { it.cancel() }
        jobs.clear()
    }
}
