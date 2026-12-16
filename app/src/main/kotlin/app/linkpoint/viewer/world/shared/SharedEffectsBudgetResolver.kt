package app.linkpoint.viewer.world.shared

import app.linkpoint.core.DeviceTier
import app.linkpoint.core.DeviceTierDefaults
import app.linkpoint.core.scene.BeaconClassifier
import app.linkpoint.core.scene.RenderTierPolicy
import app.linkpoint.viewer.world.GraphicsPreset
import app.linkpoint.viewer.world.ThermalPressure
import app.linkpoint.viewer.world.WeatherRenderer
import app.linkpoint.viewer.world.WorldRenderOptimization
import kotlin.math.roundToInt

/**
 * Resolved per-frame light, particle, weather, and diagnostic beacon budgets shared by both Filament
 * ([app.linkpoint.viewer.world.WorldRenderer]) and OpenGL ES
 * ([app.linkpoint.viewer.world.gles.GlesWorldRenderer]).
 */
data class ResolvedEffectsBudget(
    val maxFilamentLocalLights: Int,
    val maxGlesLocalLights: Int,
    val maxLightRangeMeters: Float,
    val allowProjectorPrefetch: Boolean,
    val maxParticles: Int,
    val particleStepDivisor: Int,
    val maxWeatherDrops: Int,
    val allowWeather: Boolean,
    val allowWeatherShelterQuery: Boolean,
    val weatherShelterCheckIntervalNs: Long,
    val flexiStepDivisor: Int = SharedFlexiblePrimPolicy.FULL_STEP_DIVISOR,
    val maxFlexiDistanceMeters: Float = SharedFlexiblePrimPolicy.MAX_FLEXI_DISTANCE_METERS,
    val maxCategoryBeacons: Int = BeaconClassifier.DEFAULT_MAX_BEACONS,
    val categoryBeaconRefreshIntervalNs: Long = SharedEffectsBudgetResolver.DEFAULT_CATEGORY_BEACON_REFRESH_INTERVAL_NS,
)

/**
 * Pure-Kotlin budget resolver that unifies [GraphicsPreset] ceilings, [DeviceTier] /
 * [DeviceTierDefaults] / [RenderTierPolicy] hardware ceilings, `drawDistanceMeters`,
 * [AdaptiveFrameGovernor.BudgetSnapshot], and immediate Battery Saver / thermal throttling overrides.
 */
object SharedEffectsBudgetResolver {
    const val DEFAULT_LIGHT_FAR_CLIP_METERS = 256f
    const val DEFAULT_WEATHER_SHELTER_CHECK_INTERVAL_NS = 350_000_000L
    const val DEFAULT_CATEGORY_BEACON_REFRESH_INTERVAL_NS = 250_000_000L
    const val MIN_LOCAL_LIGHTS = 1
    const val MIN_CATEGORY_BEACONS = 4
    private const val CONSERVE_LOCAL_LIGHT_SCALE = 0.25f
    private const val CONSERVE_MAX_PARTICLES = 384
    private const val CONSERVE_PARTICLE_STEP_DIVISOR = 3
    private const val CONSERVE_WEATHER_SHELTER_INTERVAL_SCALE = 4.0f
    private const val BALANCED_CATEGORY_BEACON_SCALE = 0.5f
    private const val CONSERVE_CATEGORY_BEACON_SCALE = 0.25f
    private const val CONSTRAINED_BEACON_INTERVAL_SCALE = 2L
    private const val BALANCED_BEACON_INTERVAL_SCALE = 2L
    private const val CONSERVE_BEACON_INTERVAL_SCALE = 4L

    fun resolve(
        preset: GraphicsPreset,
        deviceTier: DeviceTier,
        drawDistanceMeters: Float,
        governorBudget: AdaptiveFrameGovernor.BudgetSnapshot,
        batterySaverEnabled: Boolean = false,
        thermalPressure: ThermalPressure = ThermalPressure.NONE,
        lightFarClipMeters: Float = DEFAULT_LIGHT_FAR_CLIP_METERS,
        baseWeatherShelterCheckIntervalNs: Long = DEFAULT_WEATHER_SHELTER_CHECK_INTERVAL_NS,
        baseCategoryBeaconRefreshIntervalNs: Long = DEFAULT_CATEGORY_BEACON_REFRESH_INTERVAL_NS,
    ): ResolvedEffectsBudget {
        val tierDefaults = DeviceTierDefaults.forTier(deviceTier)
        val tierPolicy = RenderTierPolicy.forTier(deviceTier)
        val applyTierCeiling = deviceTier == DeviceTier.CONSTRAINED

        val baseFilamentLights = if (applyTierCeiling) {
            minOf(preset.maxFilamentLocalLights, tierDefaults.maxFilamentLocalLights)
        } else {
            preset.maxFilamentLocalLights
        }
        val baseGlesLights = if (applyTierCeiling) {
            minOf(preset.maxGlesLocalLights, tierDefaults.maxGlesLocalLights)
        } else {
            preset.maxGlesLocalLights
        }
        val baseParticles = if (applyTierCeiling) {
            minOf(preset.maxParticles, tierDefaults.maxParticles)
        } else {
            preset.maxParticles
        }
        val baseWeatherDrops = if (applyTierCeiling) {
            minOf(preset.maxWeatherDrops, tierDefaults.maxWeatherDrops)
        } else {
            preset.maxWeatherDrops
        }

        val hardThrottle = batterySaverEnabled || thermalPressure == ThermalPressure.THROTTLING
        val effectiveLocalLightScale = if (hardThrottle) {
            minOf(governorBudget.localLightScale, CONSERVE_LOCAL_LIGHT_SCALE)
        } else {
            governorBudget.localLightScale
        }.coerceIn(0f, 1f)

        val effectiveWeatherDropScale = if (hardThrottle) {
            0f
        } else {
            governorBudget.weatherDropScale
        }.coerceIn(0f, 1f)

        val effectiveGovernorParticles = if (hardThrottle) {
            minOf(governorBudget.maxParticles, CONSERVE_MAX_PARTICLES)
        } else {
            governorBudget.maxParticles
        }.coerceAtLeast(0)

        val effectiveParticleStepDivisor = if (hardThrottle) {
            maxOf(governorBudget.particleStepDivisor, CONSERVE_PARTICLE_STEP_DIVISOR)
        } else {
            governorBudget.particleStepDivisor
        }.coerceAtLeast(1)

        val effectiveShelterIntervalScale = if (hardThrottle) {
            maxOf(governorBudget.weatherShelterCheckIntervalScale, CONSERVE_WEATHER_SHELTER_INTERVAL_SCALE)
        } else {
            governorBudget.weatherShelterCheckIntervalScale
        }.coerceAtLeast(1f)

        val maxFilamentLocalLights = if (baseFilamentLights <= 0) {
            0
        } else {
            (baseFilamentLights * effectiveLocalLightScale)
                .roundToInt()
                .coerceIn(MIN_LOCAL_LIGHTS, LocalLightBudgeter.DEFAULT_FILAMENT_MAX_LOCAL_LIGHTS)
        }
        val maxGlesLocalLights = if (baseGlesLights <= 0) {
            0
        } else {
            (baseGlesLights * effectiveLocalLightScale)
                .roundToInt()
                .coerceIn(MIN_LOCAL_LIGHTS, LocalLightBudgeter.DEFAULT_GLES_MAX_LOCAL_LIGHTS)
        }

        val clampedDrawDistance = WorldRenderOptimization.clampDrawDistance(drawDistanceMeters)
        val effectiveDrawDistance = WorldRenderOptimization.resolveEffectiveDrawDistanceMeters(
            userDrawDistanceMeters = clampedDrawDistance,
            drawDistanceScale = governorBudget.drawDistanceScale,
        )
        val maxLightRangeMeters = effectiveDrawDistance
            .coerceAtMost(clampedDrawDistance)
            .coerceAtMost(lightFarClipMeters.coerceAtLeast(1f))

        val allowProjectorPrefetch = !hardThrottle && governorBudget.allowProjectorPrefetch

        val maxParticles = minOf(baseParticles, effectiveGovernorParticles).coerceAtLeast(0)

        val maxWeatherDrops = if (effectiveWeatherDropScale <= 0f || baseWeatherDrops <= 0) {
            0
        } else {
            (baseWeatherDrops * effectiveWeatherDropScale)
                .roundToInt()
                .coerceIn(1, WeatherRenderer.DROP_COUNT)
        }
        val allowWeather = !hardThrottle && maxWeatherDrops > 0
        val allowWeatherShelterQuery = allowWeather
        val weatherShelterCheckIntervalNs =
            (baseWeatherShelterCheckIntervalNs.coerceAtLeast(1L) * effectiveShelterIntervalScale).toLong()

        val effectiveFlexiStepDivisor = maxOf(
            governorBudget.flexiStepDivisor.coerceAtLeast(1),
            SharedFlexiblePrimPolicy.resolveStepDivisor(
                tier = governorBudget.tier,
                batterySaverEnabled = batterySaverEnabled,
                thermalPressure = thermalPressure,
            ),
        )

        val beaconScale = when {
            hardThrottle || governorBudget.tier == AdaptiveFrameGovernor.BudgetTier.CONSERVE ->
                CONSERVE_CATEGORY_BEACON_SCALE

            governorBudget.tier == AdaptiveFrameGovernor.BudgetTier.BALANCED ->
                BALANCED_CATEGORY_BEACON_SCALE

            else -> 1.0f
        }
        val maxCategoryBeacons = (tierPolicy.maxCategoryBeacons * beaconScale)
            .roundToInt()
            .coerceIn(MIN_CATEGORY_BEACONS, tierPolicy.maxCategoryBeacons)

        val tierIntervalScale = if (applyTierCeiling) CONSTRAINED_BEACON_INTERVAL_SCALE else 1L
        val loadIntervalScale = when {
            hardThrottle || governorBudget.tier == AdaptiveFrameGovernor.BudgetTier.CONSERVE ->
                CONSERVE_BEACON_INTERVAL_SCALE

            governorBudget.tier == AdaptiveFrameGovernor.BudgetTier.BALANCED ->
                BALANCED_BEACON_INTERVAL_SCALE

            else -> 1L
        }
        val categoryBeaconRefreshIntervalNs =
            baseCategoryBeaconRefreshIntervalNs.coerceAtLeast(1L) * tierIntervalScale * loadIntervalScale

        return ResolvedEffectsBudget(
            maxFilamentLocalLights = maxFilamentLocalLights,
            maxGlesLocalLights = maxGlesLocalLights,
            maxLightRangeMeters = maxLightRangeMeters,
            allowProjectorPrefetch = allowProjectorPrefetch,
            maxParticles = maxParticles,
            particleStepDivisor = effectiveParticleStepDivisor,
            maxWeatherDrops = maxWeatherDrops,
            allowWeather = allowWeather,
            allowWeatherShelterQuery = allowWeatherShelterQuery,
            weatherShelterCheckIntervalNs = weatherShelterCheckIntervalNs,
            flexiStepDivisor = effectiveFlexiStepDivisor,
            maxFlexiDistanceMeters = SharedFlexiblePrimPolicy.MAX_FLEXI_DISTANCE_METERS,
            maxCategoryBeacons = maxCategoryBeacons,
            categoryBeaconRefreshIntervalNs = categoryBeaconRefreshIntervalNs,
        )
    }
}
