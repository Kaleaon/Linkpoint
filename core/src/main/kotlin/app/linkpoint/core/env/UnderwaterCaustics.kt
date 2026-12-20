package app.linkpoint.core.env

import app.linkpoint.core.DeviceTier
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.sin

/**
 * Tier-resolved configuration for procedural depth-attenuated underwater caustics on submerged
 * terrain/surfaces.
 *
 * When [enabled] is `false`, `strength` is `0f` and the terrain shader skips the caustics block
 * completely so low-end / constrained / battery-saver devices pay zero extra fragment ALU cost.
 */
data class UnderwaterCausticsConfig(
    val enabled: Boolean,
    val strength: Float,
    val maxDepthMeters: Float,
) {
    companion object {
        val DISABLED = UnderwaterCausticsConfig(
            enabled = false,
            strength = 0f,
            maxDepthMeters = 0f,
        )

        val STANDARD = UnderwaterCausticsConfig(
            enabled = true,
            strength = 0.45f,
            maxDepthMeters = 14f,
        )

        val HIGH = UnderwaterCausticsConfig(
            enabled = true,
            strength = 0.65f,
            maxDepthMeters = 18f,
        )
    }
}

/**
 * Pure-JVM tier and power-guardrail policy for procedural underwater caustics, mapping
 * [DeviceTier] and the 7-step graphics preset level (`0` = Low, `1` = Low-Mid, `2` = Mid,
 * `3` = Mid-High, `4` = High, `5` = High-Ultra, `6` = Ultra) to an [UnderwaterCausticsConfig].
 */
object UnderwaterCausticsPolicy {
    fun resolve(
        deviceTier: DeviceTier,
        presetLevel: Int,
        batterySaverEnabled: Boolean = false,
        thermalThrottling: Boolean = false,
        conserveMode: Boolean = false,
    ): UnderwaterCausticsConfig {
        if (
            deviceTier == DeviceTier.CONSTRAINED ||
            presetLevel <= 1 ||
            batterySaverEnabled ||
            thermalThrottling ||
            conserveMode
        ) {
            return UnderwaterCausticsConfig.DISABLED
        }
        return if (deviceTier == DeviceTier.HIGH_END && presetLevel >= 4) {
            UnderwaterCausticsConfig.HIGH
        } else {
            UnderwaterCausticsConfig.STANDARD
        }
    }
}

/**
 * Pure-JVM reference math and EEP light-color resolver for procedural depth-attenuated
 * underwater caustics (matching the GLSL dual-layer pattern in `materials/terrain.mat`).
 */
object UnderwaterCaustics {
    /**
     * Resolves the linear RGB caustics tint from the active EEP [lightDiffuse] color and
     * sun/moon elevation `lightDirZ`, fading smoothly to zero near and below the horizon.
     */
    fun resolveTintColor(
        lightDiffuseR: Float,
        lightDiffuseG: Float,
        lightDiffuseB: Float,
        lightDirZ: Float,
        outRgb: FloatArray,
    ) {
        val sunElevation = ((lightDirZ - 0.05f) / 0.35f).coerceIn(0f, 1f)
        val sunFactor = sunElevation * sunElevation * (3f - 2f * sunElevation)
        outRgb[0] = lightDiffuseR.coerceAtLeast(0f) * sunFactor
        outRgb[1] = lightDiffuseG.coerceAtLeast(0f) * sunFactor
        outRgb[2] = lightDiffuseB.coerceAtLeast(0f) * sunFactor
    }

    /**
     * Evaluates the scalar procedural caustic intensity at a submerged world position, matching
     * the dual-layer animated wave-interference formula in `materials/terrain.mat`.
     */
    fun evaluateIntensity(
        worldX: Float,
        worldY: Float,
        worldZ: Float,
        waterHeight: Float,
        timeSeconds: Float,
        sunDirX: Float,
        sunDirY: Float,
        sunDirZ: Float,
        surfaceNormalDotSun: Float,
        fogDensity: Float,
        config: UnderwaterCausticsConfig,
    ): Float {
        if (!config.enabled || config.strength <= 0.001f) return 0f
        val submergedDepth = waterHeight - worldZ
        if (submergedDepth <= 0f) return 0f
        if (config.maxDepthMeters > 0f && submergedDepth > config.maxDepthMeters * 2f) return 0f

        val sunFade = ((sunDirZ - 0.05f) / 0.35f).coerceIn(0f, 1f)
        val ndl = max(surfaceNormalDotSun, 0f)
        if (sunFade <= 0f || ndl <= 0f) return 0f

        // Smooth shoreline ramp (prevents harsh edge right at z = waterHeight) * exponential depth attenuation.
        val shoreT = (submergedDepth / 0.35f).coerceIn(0f, 1f)
        val shoreFade = shoreT * shoreT * (3f - 2f * shoreT)
        val safeFog = fogDensity.coerceAtLeast(0f)
        val depthAtten = exp(-submergedDepth * (0.14f + safeFog * 0.08f))

        // Refracted projection along sun direction onto the submerged surface.
        val projX = worldX - sunDirX * submergedDepth * 0.35f
        val projY = worldY - sunDirY * submergedDepth * 0.35f

        val t = timeSeconds * 1.15f
        val p1x = projX * 0.65f + t * 0.70f
        val p1y = projY * 0.65f - t * 0.55f
        val p2x = projX * 0.48f - projY * 0.52f - t * 0.60f
        val p2y = projX * 0.52f + projY * 0.48f + t * 0.80f

        val layer1 = 0.5f + 0.5f * sin(p1x + sin(p1y * 1.3f + t * 0.4f)) * sin(p1y - sin(p1x * 1.1f - t * 0.3f))
        val layer2 = 0.5f + 0.5f * sin(p2x - sin(p2y * 1.2f - t * 0.5f)) * sin(p2y + sin(p2x * 1.4f + t * 0.35f))
        val combined = (layer1 * layer2).coerceIn(0f, 1f)
        // Sharpen bright caustic filaments via quadratic curve.
        val filaments = combined * combined * 2.2f

        return (filaments * shoreFade * depthAtten * ndl * sunFade * config.strength).coerceAtLeast(0f)
    }
}
