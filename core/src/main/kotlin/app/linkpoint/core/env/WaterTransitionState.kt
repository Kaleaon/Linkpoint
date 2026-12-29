package app.linkpoint.core.env

import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Evaluated above-water / underwater camera transition state at a single frame.
 *
 * - [isUnderwater]: canonical `cameraZ < waterHeight` flag (matching [WaterFog.cameraUnderWater]).
 * - [submersionFactor]: smooth `[0, 1]` transition across `waterHeight ± meniscusHalfBandMeters`
 *   (`0` fully above band, `0.5` exactly at the waterline, `1` fully submerged).
 * - [meniscusIntensity]: smooth `[0, 1]` bell peaking at `1` right at the waterline and decaying
 *   to `0` outside the meniscus band.
 * - [effectiveFogDensity]: fog density smoothly interpolated between above-water `rawDensity`
 *   and underwater `WaterFog.modifiedWaterFogDensity(..., true)` across the meniscus band.
 */
data class WaterTransitionSample(
    val isUnderwater: Boolean,
    val signedHeightAboveWater: Float,
    val submersionFactor: Float,
    val meniscusIntensity: Float,
    val effectiveFogDensity: Float,
)

/**
 * Pure-JVM evaluator for smooth above/underwater waterline meniscus transitions and
 * physically grounded Snell's window transmission (air/water `IOR = 1.333`, critical cone
 * half-angle `~48.6°`, `cos(theta_c) ≈ 0.661`).
 */
object WaterTransitionEvaluator {
    /** Standard refractive index of water relative to air (`n_water / n_air`). */
    const val WATER_IOR = 1.333f

    /** Cosine of Snell's window critical angle from zenith: `sqrt(1 - (1 / 1.333)^2) ≈ 0.6612`. */
    val SNELL_CRITICAL_COS: Float = sqrt(1f - (1f / WATER_IOR) * (1f / WATER_IOR))

    /** Default half-height of the smooth waterline meniscus transition band in meters. */
    const val DEFAULT_MENISCUS_HALF_BAND_METERS = 0.18f

    fun evaluate(
        cameraZ: Float,
        waterHeight: Float,
        rawFogDensity: Float,
        fogModifier: Double,
        meniscusHalfBandMeters: Float = DEFAULT_MENISCUS_HALF_BAND_METERS,
    ): WaterTransitionSample {
        if (!cameraZ.isFinite() || !waterHeight.isFinite()) {
            val safeDensity = if (rawFogDensity.isFinite()) rawFogDensity else 0f
            return WaterTransitionSample(
                isUnderwater = false,
                signedHeightAboveWater = 0f,
                submersionFactor = 0f,
                meniscusIntensity = 0f,
                effectiveFogDensity = safeDensity,
            )
        }
        val signedHeight = cameraZ - waterHeight
        val isUnderwater = WaterFog.cameraUnderWater(cameraZ.toDouble(), waterHeight.toDouble())
        val band = if (meniscusHalfBandMeters.isFinite()) meniscusHalfBandMeters.coerceAtLeast(0f) else 0f

        val submersion = if (band <= 1e-5f) {
            if (isUnderwater) 1f else 0f
        } else {
            // Map +band -> 0.0, -band -> 1.0 using cubic smoothstep.
            val t = ((band - signedHeight) / (2f * band)).coerceIn(0f, 1f)
            t * t * (3f - 2f * t)
        }

        val meniscus = if (band <= 1e-5f) {
            0f
        } else {
            val edgeDist = (abs(signedHeight) / band).coerceIn(0f, 1f)
            val inv = 1f - edgeDist
            inv * inv * (3f - 2f * inv)
        }

        val safeRawDensity = if (rawFogDensity.isFinite()) rawFogDensity.toDouble() else 0.0
        val aboveDensity = safeRawDensity
        val belowDensity = WaterFog.modifiedWaterFogDensity(safeRawDensity, fogModifier, underwater = true)
        val blendedDensity = (aboveDensity + (belowDensity - aboveDensity) * submersion.toDouble()).toFloat()

        return WaterTransitionSample(
            isUnderwater = isUnderwater,
            signedHeightAboveWater = signedHeight,
            submersionFactor = submersion,
            meniscusIntensity = meniscus,
            effectiveFogDensity = blendedDensity,
        )
    }

    /**
     * Evaluates Snell's window transmission factor in `[0, 1]` for an upward-looking ray with
     * cosine `upwardCos = clamp(-viewDir.z, 0, 1)` (where `1` is straight up at zenith and `0`
     * is horizontal).
     *
     * Rays inside the critical cone (`upwardCos > SNELL_CRITICAL_COS`) transmit sky light (`-> 1`),
     * while rays outside the critical cone undergo total internal reflection (`-> 0`).
     */
    fun snellWindowTransmission(
        upwardCos: Float,
        edgeSoftness: Float = 0.08f,
    ): Float {
        if (!upwardCos.isFinite()) return 0f
        val c = upwardCos.coerceIn(0f, 1f)
        val soft = edgeSoftness.coerceIn(0.01f, 0.25f)
        val low = (SNELL_CRITICAL_COS - soft).coerceIn(0f, 1f)
        val high = (SNELL_CRITICAL_COS + soft).coerceIn(low + 1e-4f, 1f)
        val t = ((c - low) / (high - low)).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }
}
