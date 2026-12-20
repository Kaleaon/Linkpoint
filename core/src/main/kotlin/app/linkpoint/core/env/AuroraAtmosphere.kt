package app.linkpoint.core.env

import app.linkpoint.core.scene.CameraPose
import app.linkpoint.core.scene.Vec3
import app.linkpoint.core.scene.smoothstep
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt
import kotlin.math.tan

/** Visual presentation mode for avatars while their textures and rigged attachments stream in. */
enum class AvatarLoadingSilhouetteMode(val prefKey: String) {
    /** Glowing 3D Fresnel rim outline with a smooth feet-up reveal wipe once loaded. */
    FRESNEL_REVEAL("fresnel_reveal"),

    /** Lightweight flat translucent silhouette without Fresnel math or vertical clip sweep. */
    SIMPLE_SILHOUETTE("simple_silhouette"),

    /** Disabled — render avatar parts directly as they arrive. */
    OFF("off"),
    ;

    companion object {
        fun fromPrefKey(raw: String?): AvatarLoadingSilhouetteMode = entries.firstOrNull { it.prefKey.equals(raw, ignoreCase = true) } ?: FRESNEL_REVEAL
    }
}

/**
 * Shared Aurora-Viewer–inspired atmosphere, post-processing, and streaming configuration
 * consumed identically by both the OpenGL ES and Filament rendering backends.
 */
data class AuroraRenderSettings(
    val godRaysEnabled: Boolean = true,
    /** Crepuscular ray intensity multiplier in [0f, 1f]. */
    val godRaysIntensity: Float = 0.65f,
    val skyAuroraEnabled: Boolean = true,
    /** Night/twilight northern lights intensity multiplier in [0f, 1f]. */
    val skyAuroraIntensity: Float = 0.55f,
    /** When true, displays sky aurora regardless of sun elevation (useful in PhotoTools). */
    val skyAuroraForcePreview: Boolean = false,
    /** Atmospheric fog density multiplier in [0f, 2f] (1.0 = region EEP baseline). */
    val fogDensityMultiplier: Float = 1.0f,
    /** Bloom/glow post-processing strength in [0f, 1.5f]. */
    val bloomStrength: Float = 0.55f,
    /** Prioritize self & nearby avatars ahead of distant scenery during streaming. */
    val progressiveAvatarStreaming: Boolean = true,
    /** Stylized loading silhouette & feet-up reveal mode for streaming avatars. */
    val avatarLoadingSilhouetteMode: AvatarLoadingSilhouetteMode = AvatarLoadingSilhouetteMode.FRESNEL_REVEAL,
) {
    fun normalized(): AuroraRenderSettings = copy(
        godRaysIntensity = godRaysIntensity.coerceIn(0f, 1f),
        skyAuroraIntensity = skyAuroraIntensity.coerceIn(0f, 1f),
        fogDensityMultiplier = fogDensityMultiplier.coerceIn(0f, 2f),
        bloomStrength = bloomStrength.coerceIn(0f, 1.5f),
    )

    companion object {
        val DEFAULT = AuroraRenderSettings()
    }
}

/**
 * Per-frame solved atmosphere, crepuscular god-ray, sky-aurora, fog, and bloom parameters.
 * Pure Kotlin math in `core` so OpenGL ES, Filament, and JVM unit tests share one source of truth.
 */
class AuroraAtmosphereFrame(
    val godRaysStrength: Float,
    val sunScreenU: Float,
    val sunScreenV: Float,
    val godRaysColor: FloatArray,
    val lightIsSun: Boolean,
    val sunAlignment: Float,
    val auroraStrength: Float,
    val auroraPhase: Float,
    val auroraPrimaryColor: FloatArray,
    val auroraSecondaryColor: FloatArray,
    val fogDensity: Float,
    val fogHeightFalloff: Float,
    val fogHorizonColor: FloatArray,
    val fogInscatterColor: FloatArray,
    val fogInscatterPower: Float,
    val underwater: Boolean,
    val bloomEnabled: Boolean,
    val bloomStrength: Float,
    val bloomThreshold: Float,
    val exposure: Float,
    val skyFogDensity: Float = fogDensity,
    val skyFogHeightFalloff: Float = fogHeightFalloff,
    val skyFogHorizonColor: FloatArray = fogHorizonColor,
)

/**
 * Pure-Kotlin solver for Aurora-Viewer visual effects:
 * - Screen-space sun & moon crepuscular god-ray projection, elevation envelope, and cloud modulation
 * - Night & twilight sky aurora visibility curve and curtain phase
 * - Height-aware + directional Mie-inscatter atmospheric fog
 * - Unified bloom & exposure parameters for ES 3.0/2.0 and Filament
 */
object AuroraAtmosphere {

    private val AURORA_EMERALD = floatArrayOf(0.14f, 0.92f, 0.60f)
    private val AURORA_VIOLET = floatArrayOf(0.56f, 0.24f, 0.90f)
    private val MOON_RAY_TINT = floatArrayOf(0.68f, 0.80f, 1.00f)

    fun evaluate(
        sample: EnvSample,
        cameraPose: CameraPose,
        aspectRatio: Float,
        waterHeight: Float,
        timeSeconds: Float,
        settings: AuroraRenderSettings = AuroraRenderSettings.DEFAULT,
        glowEnabled: Boolean = true,
    ): AuroraAtmosphereFrame {
        val cfg = settings.normalized()
        val sky = sample.sky
        val st = sample.state
        val underwater = cameraPose.eye.z < waterHeight

        // Active directional light vector (normalized, Z-up).
        val rawLx = st.lightDirection[0].toFloat()
        val rawLy = st.lightDirection[1].toFloat()
        val rawLz = st.lightDirection[2].toFloat()
        val lLen = sqrt(rawLx * rawLx + rawLy * rawLy + rawLz * rawLz).coerceAtLeast(1e-5f)
        val lx = rawLx / lLen
        val ly = rawLy / lLen
        val lz = rawLz / lLen

        // Camera orthonormal basis in Z-up region coordinates.
        val fwd = (cameraPose.center - cameraPose.eye).normalized(1e-5f, Vec3(1f, 0f, 0f))
        val upHint = cameraPose.up.normalized(1e-5f, Vec3(0f, 0f, 1f))
        val right = fwd.cross(upHint).normalized(1e-5f, Vec3(0f, -1f, 0f))
        val camUp = right.cross(fwd).normalized(1e-5f, Vec3(0f, 0f, 1f))

        val forwardDot = (fwd.x * lx + fwd.y * ly + fwd.z * lz)
        val rightDot = (right.x * lx + right.y * ly + right.z * lz)
        val upDot = (camUp.x * lx + camUp.y * ly + camUp.z * lz)

        // Project light direction to normalized screen coordinates [0, 1] (clamped safely off-screen).
        val safeAspect = aspectRatio.coerceIn(0.35f, 4.0f)
        val fovRad = (cameraPose.fovYDegrees.coerceIn(25f, 120f) * PI / 180.0).toFloat()
        val tanHalfY = tan(fovRad * 0.5f).coerceAtLeast(0.1f)
        val tanHalfX = tanHalfY * safeAspect
        val projDenom = max(forwardDot, 0.12f)
        val ndcX = (rightDot / (projDenom * tanHalfX)).coerceIn(-1.6f, 1.6f)
        val ndcY = (upDot / (projDenom * tanHalfY)).coerceIn(-1.6f, 1.6f)
        val sunScreenU = ndcX * 0.5f + 0.5f
        val sunScreenV = ndcY * 0.5f + 0.5f

        // Crepuscular god rays envelope:
        //  - Requires forward hemisphere alignment (smooth ramp from dot 0.15 to 0.95)
        //  - Smooth horizon fade as light sets below horizon; gentle boost near golden-hour grazing angles
        //  - Modulated by cloud cover so moderate clouds accentuate shafts without vanishing in clear skies
        val alignment = smoothstep(0.12f, 0.96f, forwardDot)
        val horizonFade = smoothstep(-0.08f, 0.12f, lz)
        val goldenHourBoost = 1.0f + 0.35f * (1.0f - smoothstep(0.08f, 0.65f, abs(lz)))
        val cloudCoverage = sky.cloudPosDensity1.getOrElse(2) { 0.35 }.toFloat().coerceIn(0f, 1f)
        val cloudAccent = (0.78f + 0.32f * smoothstep(0.05f, 0.55f, cloudCoverage) * (1f - 0.55f * smoothstep(0.75f, 1f, cloudCoverage)))
        val bodyScale = if (st.sunUp) 1.0f else 0.58f
        val offScreenDist = max(abs(ndcX) - 1.0f, abs(ndcY) - 1.0f).coerceAtLeast(0f)
        val offScreenFade = 1.0f - smoothstep(0.0f, 0.6f, offScreenDist)

        val godRaysStrength = if (!cfg.godRaysEnabled || underwater || cfg.godRaysIntensity <= 0.001f) {
            0f
        } else {
            (cfg.godRaysIntensity * alignment * horizonFade * goldenHourBoost * cloudAccent * bodyScale * offScreenFade)
                .coerceIn(0f, 1.0f)
        }

        val sunColor = sample.lightColor
        val godRaysColor = if (st.sunUp) {
            // Warm atmospheric gold blended with the region's actual EEP sunlight color.
            val r = (sunColor[0].toFloat() * 0.78f + 0.28f).coerceIn(0.35f, 1.25f)
            val g = (sunColor[1].toFloat() * 0.72f + 0.20f).coerceIn(0.28f, 1.15f)
            val b = (sunColor[2].toFloat() * 0.58f + 0.10f).coerceIn(0.18f, 1.05f)
            floatArrayOf(r, g, b)
        } else {
            floatArrayOf(
                (MOON_RAY_TINT[0] * 0.75f + sunColor[0].toFloat() * 0.35f).coerceIn(0.35f, 1.0f),
                (MOON_RAY_TINT[1] * 0.75f + sunColor[1].toFloat() * 0.35f).coerceIn(0.45f, 1.0f),
                (MOON_RAY_TINT[2] * 0.80f + sunColor[2].toFloat() * 0.30f).coerceIn(0.60f, 1.1f),
            )
        }

        // Sky aurora (northern lights) visibility: emerges naturally during twilight & night,
        // or whenever PhotoTools force-preview is toggled on.
        val sunZ = if (st.sunUp) lz else -abs(lz)
        val nightVisibility = if (cfg.skyAuroraForcePreview) {
            1.0f
        } else {
            val twilightCurve = 1.0f - smoothstep(-0.10f, 0.16f, sunZ)
            if (!st.sunUp) max(twilightCurve, 0.85f) else twilightCurve
        }
        val auroraStrength = if (!cfg.skyAuroraEnabled || underwater || cfg.skyAuroraIntensity <= 0.001f) {
            0f
        } else {
            (cfg.skyAuroraIntensity * nightVisibility).coerceIn(0f, 1.0f)
        }
        val auroraPhase = ((timeSeconds * 0.18f) % (2.0 * PI).toFloat()).let { if (it < 0f) it + (2.0 * PI).toFloat() else it }

        // Atmospheric distance + height fog parameters.
        val hazeBase = (
            sky.hazeDensity.toFloat().coerceIn(0.05f, 2.5f) * 0.0042f +
                sky.hazeHorizon.toFloat().coerceIn(0f, 1.5f) * 0.0018f
            )
        val skyFogDensity = (hazeBase * cfg.fogDensityMultiplier).coerceIn(0f, 0.035f)
        val skyFogHeightFalloff = (0.012f + 0.006f * cfg.fogDensityMultiplier).coerceIn(0.004f, 0.03f)
        val bh = sky.blueHorizon
        val amb = sample.ambientColor
        val dayMix = if (st.sunUp) 0.76f else 0.42f
        val skyFogHorizonColor = floatArrayOf(
            (bh[0].toFloat() * dayMix + amb[0].toFloat() * (1f - dayMix)).coerceIn(0.02f, 1f),
            (bh[1].toFloat() * dayMix + amb[1].toFloat() * (1f - dayMix)).coerceIn(0.03f, 1f),
            (bh[2].toFloat() * dayMix + amb[2].toFloat() * (1f - dayMix)).coerceIn(0.05f, 1f),
        )
        val fogDensity = if (underwater) {
            val w = sample.water
            WaterFog.modifiedWaterFogDensity(w.fogDensity, w.fogMod, true).toFloat().coerceIn(0.02f, 4.0f)
        } else {
            skyFogDensity
        }
        val fogHeightFalloff = if (underwater) 0.0f else skyFogHeightFalloff

        val fogHorizonColor = if (underwater) {
            floatArrayOf(
                sample.water.fogColor[0].toFloat().coerceIn(0f, 1f),
                sample.water.fogColor[1].toFloat().coerceIn(0f, 1f),
                sample.water.fogColor[2].toFloat().coerceIn(0f, 1f),
            )
        } else {
            skyFogHorizonColor
        }

        val fogInscatterColor = floatArrayOf(
            godRaysColor[0].coerceIn(0.15f, 1.15f),
            godRaysColor[1].coerceIn(0.15f, 1.15f),
            godRaysColor[2].coerceIn(0.15f, 1.15f),
        )
        val fogInscatterPower = if (st.sunUp) 6.5f else 5.0f

        val effectiveBloomEnabled = glowEnabled && cfg.bloomStrength > 0.01f
        val effectiveBloomStrength = if (effectiveBloomEnabled) cfg.bloomStrength else 0f
        val bloomThreshold = (1.05f - 0.18f * min(effectiveBloomStrength, 1.0f)).coerceIn(0.75f, 1.15f)
        val exposure = if (st.sunUp) 1.0f else 1.08f

        return AuroraAtmosphereFrame(
            godRaysStrength = godRaysStrength,
            sunScreenU = sunScreenU,
            sunScreenV = sunScreenV,
            godRaysColor = godRaysColor,
            lightIsSun = st.sunUp,
            sunAlignment = alignment,
            auroraStrength = auroraStrength,
            auroraPhase = auroraPhase,
            auroraPrimaryColor = AURORA_EMERALD.copyOf(),
            auroraSecondaryColor = AURORA_VIOLET.copyOf(),
            fogDensity = fogDensity,
            fogHeightFalloff = fogHeightFalloff,
            fogHorizonColor = fogHorizonColor,
            fogInscatterColor = fogInscatterColor,
            fogInscatterPower = fogInscatterPower,
            underwater = underwater,
            bloomEnabled = effectiveBloomEnabled,
            bloomStrength = effectiveBloomStrength,
            bloomThreshold = bloomThreshold,
            exposure = exposure,
            skyFogDensity = skyFogDensity,
            skyFogHeightFalloff = skyFogHeightFalloff,
            skyFogHorizonColor = skyFogHorizonColor,
        )
    }
}
