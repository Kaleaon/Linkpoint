package app.linkpoint.core.env

import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.scene.Vec3
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin

/** Precipitation particle regime rendered by Linkpoint's world-space GPU weather volume. */
enum class PrecipitationKind(val label: String, val shaderId: Float) {
    NONE("Clear", 0f),
    RAIN("Rain", 1f),
    SNOW("Snow", 2f),
    SLEET("Sleet", 3f),
}

/** One-tap Aurora-inspired weather presets combining precipitation, wind, and storm lightning. */
enum class WeatherPreset(
    val label: String,
    val precipitationKind: PrecipitationKind,
    val defaultIntensity: Float,
    val defaultWindSpeed: Float,
    val defaultWindDirectionDeg: Float,
    val defaultLightningFrequency: Float,
    val fogBoostMultiplier: Float,
) {
    CLEAR("Clear", PrecipitationKind.NONE, 0f, 0.1f, 35f, 0f, 1.0f),
    LIGHT_RAIN("Light Rain", PrecipitationKind.RAIN, 0.45f, 0.30f, 55f, 0f, 1.15f),
    THUNDERSTORM("Thunderstorm", PrecipitationKind.RAIN, 0.92f, 0.78f, 115f, 0.75f, 1.45f),
    GENTLE_SNOW("Gentle Snow", PrecipitationKind.SNOW, 0.55f, 0.22f, 25f, 0f, 1.20f),
    BLIZZARD("Blizzard", PrecipitationKind.SNOW, 0.96f, 0.88f, 210f, 0f, 1.60f),
    MISTY_FOG("Misty Fog", PrecipitationKind.SLEET, 0.28f, 0.16f, 10f, 0f, 1.75f),
    NORTHERN_LIGHTS("Northern Lights", PrecipitationKind.SNOW, 0.20f, 0.15f, 320f, 0f, 1.10f),
    ;

    fun toSettings(shelterCullingEnabled: Boolean = true): WeatherSettings = WeatherSettings(
        preset = this,
        precipitationKind = precipitationKind,
        intensity = defaultIntensity,
        windSpeed = defaultWindSpeed,
        windDirectionDeg = defaultWindDirectionDeg,
        lightningFrequency = defaultLightningFrequency,
        shelterCullingEnabled = shelterCullingEnabled,
    )

    companion object {
        fun fromKey(key: String?): WeatherPreset = entries.firstOrNull { it.name.equals(key, ignoreCase = true) } ?: CLEAR
    }
}

/** User-configurable Aurora dynamic weather controls. */
data class WeatherSettings(
    val preset: WeatherPreset = WeatherPreset.CLEAR,
    val precipitationKind: PrecipitationKind = PrecipitationKind.NONE,
    val intensity: Float = 0f,
    val windSpeed: Float = 0.25f,
    val windDirectionDeg: Float = 45f,
    val lightningFrequency: Float = 0f,
    val shelterCullingEnabled: Boolean = true,
) {
    companion object {
        val DEFAULT = WeatherSettings()
    }
}

/** Per-frame evaluated GPU parameters for `weather_precip.mat` and storm directional lightning. */
data class WeatherFrame(
    val precipitationKind: PrecipitationKind,
    val isPrecipitationVisible: Boolean,
    val activeDensity: Float,
    val fallSpeedMetersPerSec: Float,
    val windDriftX: Float,
    val windDriftY: Float,
    val dropWidthMeters: Float,
    val streakHeightMeters: Float,
    val swayAmplitudeMeters: Float,
    val tintR: Float,
    val tintG: Float,
    val tintB: Float,
    val lightningFlashIntensity: Float,
    val sheltered: Boolean,
    val underwater: Boolean,
    val volumeSizeX: Float = 24f,
    val volumeSizeY: Float = 24f,
    val volumeSizeZ: Float = 18f,
) {
    companion object {
        val CLEAR = WeatherFrame(
            precipitationKind = PrecipitationKind.NONE,
            isPrecipitationVisible = false,
            activeDensity = 0f,
            fallSpeedMetersPerSec = 0f,
            windDriftX = 0f,
            windDriftY = 0f,
            dropWidthMeters = 0.02f,
            streakHeightMeters = 0.4f,
            swayAmplitudeMeters = 0f,
            tintR = 0.85f,
            tintG = 0.90f,
            tintB = 0.96f,
            lightningFlashIntensity = 0f,
            sheltered = false,
            underwater = false,
        )
    }
}

/**
 * Pure-Kotlin solver for Aurora-inspired dynamic weather shaders:
 * - World-space Z-up rain, snow, and sleet dynamics
 * - Wind-slanted drift velocity and snow flutter sway
 * - Deterministic double-pulse storm sheet lightning
 * - Automatic underwater suppression and overhead solid-prim roof shelter culling
 */
object WeatherEngine {
    private const val FLAG_PHANTOM = 0x00000400L

    fun evaluate(
        settings: WeatherSettings,
        cameraEye: Vec3,
        waterHeight: Float,
        timeSeconds: Float,
        overheadRoofDetected: Boolean = false,
    ): WeatherFrame {
        val clampedIntensity = settings.intensity.coerceIn(0f, 1f)
        val underwater = cameraEye.z < (waterHeight - 0.15f)
        val sheltered = settings.shelterCullingEnabled && overheadRoofDetected
        val hasPrecip = settings.precipitationKind != PrecipitationKind.NONE && clampedIntensity > 0.01f
        val visible = hasPrecip && !underwater && !sheltered

        val windClamped = settings.windSpeed.coerceIn(0f, 1f)
        val windRad = settings.windDirectionDeg * (PI.toFloat() / 180f)
        val maxWindMps = when (settings.precipitationKind) {
            PrecipitationKind.RAIN -> 9.5f
            PrecipitationKind.SNOW -> 6.0f
            PrecipitationKind.SLEET -> 7.0f
            PrecipitationKind.NONE -> 0f
        }
        val windMag = windClamped * maxWindMps
        val driftX = cos(windRad) * windMag
        val driftY = sin(windRad) * windMag

        val fallSpeed: Float
        val dropWidth: Float
        val streakHeight: Float
        val swayAmp: Float
        val tintR: Float
        val tintG: Float
        val tintB: Float
        when (settings.precipitationKind) {
            PrecipitationKind.RAIN -> {
                fallSpeed = 12.5f + clampedIntensity * 6.5f
                dropWidth = 0.022f
                streakHeight = 0.65f + clampedIntensity * 0.45f
                swayAmp = 0.03f
                tintR = 0.78f
                tintG = 0.86f
                tintB = 0.95f
            }

            PrecipitationKind.SNOW -> {
                fallSpeed = 1.65f + clampedIntensity * 1.4f
                dropWidth = 0.095f
                streakHeight = 0.095f
                swayAmp = 0.42f + windClamped * 0.35f
                tintR = 0.95f
                tintG = 0.97f
                tintB = 1.00f
            }

            PrecipitationKind.SLEET -> {
                fallSpeed = 6.2f + clampedIntensity * 3.0f
                dropWidth = 0.045f
                streakHeight = 0.24f
                swayAmp = 0.14f
                tintR = 0.84f
                tintG = 0.89f
                tintB = 0.95f
            }

            PrecipitationKind.NONE -> {
                fallSpeed = 0f
                dropWidth = 0.02f
                streakHeight = 0.4f
                swayAmp = 0f
                tintR = 0.85f
                tintG = 0.90f
                tintB = 0.96f
            }
        }

        val lightningFreq = settings.lightningFrequency.coerceIn(0f, 1f)
        val lightningFlash = if (!underwater && lightningFreq > 0.01f) {
            computeStormLightningPulse(timeSeconds, lightningFreq)
        } else {
            0f
        }

        return WeatherFrame(
            precipitationKind = settings.precipitationKind,
            isPrecipitationVisible = visible,
            activeDensity = if (visible) clampedIntensity else 0f,
            fallSpeedMetersPerSec = fallSpeed,
            windDriftX = driftX,
            windDriftY = driftY,
            dropWidthMeters = dropWidth,
            streakHeightMeters = streakHeight,
            swayAmplitudeMeters = swayAmp,
            tintR = tintR,
            tintG = tintG,
            tintB = tintB,
            lightningFlashIntensity = lightningFlash,
            sheltered = sheltered,
            underwater = underwater,
        )
    }

    /**
     * Fast vertical AABB overhead check against nearby non-phantom solid prims (`0.4m..28m` above
     * camera eye) to detect roofs, ceilings, and canopies without expensive raycasting.
     */
    fun isCameraSheltered(
        cameraEye: Vec3,
        nearbyObjects: List<SimObject>,
        waterHeight: Float,
    ): Boolean {
        if (cameraEye.z < waterHeight - 0.15f) return true
        for (i in 0 until nearbyObjects.size) {
            val obj = nearbyObjects[i]
            if (obj.isAvatar || obj.parentId != 0L) continue
            if ((obj.updateFlags and FLAG_PHANTOM) != 0L) continue
            val sx = obj.scale.x
            val sy = obj.scale.y
            val sz = obj.scale.z
            // Skip tiny props (lamps/signs) — roofs/ceilings span at least 2.0m horizontally.
            if (sx < 2.0f || sy < 2.0f) continue
            val dz = obj.position.z - cameraEye.z
            val halfZ = max(sz * 0.5f, 0.1f)
            if (dz + halfZ < 0.35f || dz - halfZ > 28f) continue
            val halfX = sx * 0.52f
            val halfY = sy * 0.52f
            if (abs(cameraEye.x - obj.position.x) <= halfX && abs(cameraEye.y - obj.position.y) <= halfY) {
                return true
            }
        }
        return false
    }

    /** Deterministic storm sheet-lightning pulse (double-strike envelope every ~6..15 seconds). */
    internal fun computeStormLightningPulse(timeSeconds: Float, frequency: Float): Float {
        if (frequency <= 0.01f) return 0f
        val cycleSec = (16f - frequency * 10f).coerceIn(5.5f, 16f)
        val phase = ((timeSeconds % cycleSec) + cycleSec) % cycleSec
        val strike1 = pulseEnvelope(phase, center = 0.25f, halfWidth = 0.14f)
        val strike2 = pulseEnvelope(phase, center = 0.58f, halfWidth = 0.18f) * 0.78f
        return max(strike1, strike2) * (0.55f + 0.45f * frequency)
    }

    private fun pulseEnvelope(x: Float, center: Float, halfWidth: Float): Float {
        val d = abs(x - center)
        if (d >= halfWidth) return 0f
        val u = 1f - d / halfWidth
        return u * u
    }
}
