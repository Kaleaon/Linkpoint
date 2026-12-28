package app.linkpoint.viewer.world

import androidx.annotation.StringRes
import app.linkpoint.core.DeviceTier
import app.linkpoint.core.DeviceTierDefaults
import app.linkpoint.core.diagnostics.RenderDebugFilter
import app.linkpoint.core.scene.AlphaMode
import app.linkpoint.core.scene.AlphaResolver
import app.linkpoint.core.scene.AvatarComplexity
import app.linkpoint.core.scene.FilamentDithering
import app.linkpoint.core.scene.FilamentQualityLevel
import app.linkpoint.core.scene.FilamentRenderPolicy
import app.linkpoint.core.scene.FilamentTaaBoxType
import app.linkpoint.core.scene.FilamentTaaQualityPlan
import app.linkpoint.core.scene.LegacyAlphaMode
import app.linkpoint.core.scene.PCode
import app.linkpoint.core.scene.RenderTierPolicy
import app.linkpoint.core.scene.ResolvedAlphaKind
import app.linkpoint.core.scene.ResolvedCinematicGrade
import app.linkpoint.core.scene.ResolvedFaceAlpha
import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.scene.ToneMapperCurve
import app.linkpoint.core.scene.WaterRenderLayers
import app.linkpoint.viewer.R
import app.linkpoint.viewer.world.shared.AdaptiveFrameGovernor
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Anti-aliasing mode for Filament's 3D viewport (`View.antiAliasing`,
 * `View.temporalAntiAliasingOptions`, and `View.multiSampleAntiAliasingOptions`).
 */
enum class AntiAliasingMode(
    val key: String,
    val label: String,
    val shortLabel: String,
    @param:StringRes val labelRes: Int,
    @param:StringRes val shortLabelRes: Int,
) {
    NONE(key = "none", label = "Off", shortLabel = "Off", labelRes = R.string.enum_anti_aliasing_mode_none, shortLabelRes = R.string.enum_anti_aliasing_mode_none_short_label),
    FXAA(key = "fxaa", label = "FXAA", shortLabel = "FXAA", labelRes = R.string.enum_anti_aliasing_mode_fxaa, shortLabelRes = R.string.enum_anti_aliasing_mode_fxaa_short_label),
    TAA(key = "taa", label = "TAA", shortLabel = "TAA", labelRes = R.string.enum_anti_aliasing_mode_taa, shortLabelRes = R.string.enum_anti_aliasing_mode_taa_short_label),
    MSAA_4X(key = "msaa_4x", label = "MSAA 4x", shortLabel = "MSAA 4x", labelRes = R.string.enum_anti_aliasing_mode_msaa_4x, shortLabelRes = R.string.enum_anti_aliasing_mode_msaa_4x_short_label),
    ;

    companion object {
        val DEFAULT: AntiAliasingMode = FXAA

        fun byKey(key: String?): AntiAliasingMode = entries.firstOrNull { it.key.equals(key, ignoreCase = true) } ?: DEFAULT
    }
}

/**
 * Screen-Space Ambient Occlusion (SSAO) quality tier mapped to Filament's
 * `View.AmbientOcclusionOptions`.
 */
enum class SsaoQuality(
    val key: String,
    val label: String,
    val shortLabel: String,
    @param:StringRes val labelRes: Int,
    @param:StringRes val shortLabelRes: Int,
) {
    OFF(key = "off", label = "Off", shortLabel = "Off", labelRes = R.string.enum_ssao_quality_off, shortLabelRes = R.string.enum_ssao_quality_off_short_label),
    LOW(key = "low", label = "Low", shortLabel = "Low", labelRes = R.string.enum_ssao_quality_low, shortLabelRes = R.string.enum_ssao_quality_low_short_label),
    MEDIUM(key = "medium", label = "Medium", shortLabel = "Med", labelRes = R.string.enum_ssao_quality_medium, shortLabelRes = R.string.enum_ssao_quality_medium_short_label),
    HIGH(key = "high", label = "High", shortLabel = "High", labelRes = R.string.enum_ssao_quality_high, shortLabelRes = R.string.enum_ssao_quality_high_short_label),
    ;

    companion object {
        val DEFAULT: SsaoQuality = MEDIUM

        fun byKey(key: String?): SsaoQuality = entries.firstOrNull { it.key.equals(key, ignoreCase = true) } ?: DEFAULT
    }
}

/**
 * Second Life–standard 7-step Quality & Speed graphics presets (`Low` through `Ultra`),
 * matching the official SL Viewer and Firestorm Preferences → Graphics ladder while
 * staying within safe mobile Filament GPU budgets.
 */
enum class GraphicsPreset(
    val level: Int,
    val key: String,
    val label: String,
    val shortLabel: String,
    val summary: String,
    val drawDistanceMeters: Float,
    val maxDrawnObjects: Int,
    val lodFactor: Float,
    val dynamicResolutionEnabled: Boolean,
    val dynamicResolutionMinScale: Float,
    val shadowDetail: Int,
    val shadowResolutionScale: Float,
    val glowOn: Boolean,
    /** Interior bounce-light level: 0 off, 1 dominant-colour tint, 2 strong (core/scene/InteriorLight.kt). */
    val bounceLightLevel: Int,
    /** Adaptive exposure + filmic tonemap (core/scene/InteriorLight.kt). */
    val adaptiveExposure: Boolean,
    val dynamicSkyIbl: Boolean,
    val gpuSkinningEnabled: Boolean,
    val vramBudgetMb: Int,
    val maxTextureDimension: Int,
    val maxAvatarComplexity: Int,
    val antiAliasingMode: AntiAliasingMode,
    val ssaoQuality: SsaoQuality,
    val ssrEnabled: Boolean,
    val maxFilamentLocalLights: Int,
    val maxGlesLocalLights: Int,
    val maxParticles: Int,
    val maxWeatherDrops: Int,
    /** Hardware anisotropic filtering level for Filament repeating samplers (`0f` off, `2f`, `4f`, `8f`). */
    val anisotropyLevel: Float,
    /** Slope-gated triplanar cliff projection on Filament PBR terrain (High and higher presets). */
    val terrainTriplanarEnabled: Boolean = false,
    val keepWorldSceneInBackground: Boolean = true,
    val predictiveTexturePreloading: Boolean = true,
    val auroraGodRaysEnabled: Boolean = true,
    val auroraSkyEnabled: Boolean = true,
    val pbrMaterialsEnabled: Boolean = true,
    @param:StringRes val labelRes: Int,
    @param:StringRes val shortLabelRes: Int,
    @param:StringRes val summaryRes: Int,
) {
    LOW(
        level = 0,
        key = "low",
        label = "Low",
        shortLabel = "Low",
        summary = "64m draw · 350 objects · 0.75x LOD · no shadows · max battery",
        drawDistanceMeters = 64f,
        maxDrawnObjects = 350,
        lodFactor = 0.75f,
        dynamicResolutionEnabled = true,
        dynamicResolutionMinScale = 0.60f,
        shadowDetail = 0,
        shadowResolutionScale = 0.5f,
        glowOn = false,
        bounceLightLevel = 0,
        adaptiveExposure = false,
        dynamicSkyIbl = false,
        gpuSkinningEnabled = true,
        vramBudgetMb = 64,
        maxTextureDimension = 256,
        maxAvatarComplexity = 35_000,
        antiAliasingMode = AntiAliasingMode.NONE,
        ssaoQuality = SsaoQuality.OFF,
        ssrEnabled = false,
        maxFilamentLocalLights = 6,
        maxGlesLocalLights = 2,
        maxParticles = 256,
        maxWeatherDrops = 256,
        anisotropyLevel = 0f,
        keepWorldSceneInBackground = false,
        predictiveTexturePreloading = false,
        auroraGodRaysEnabled = false,
        auroraSkyEnabled = false,
        pbrMaterialsEnabled = false,
        labelRes = R.string.enum_graphics_preset_low,
        shortLabelRes = R.string.enum_graphics_preset_low_short_label,
        summaryRes = R.string.enum_graphics_preset_low_summary,
    ),
    LOW_MID(
        level = 1,
        key = "low_mid",
        label = "Low-Mid",
        shortLabel = "Low-Mid",
        summary = "96m draw · 750 objects · 1.0x LOD · dynamic sky · no shadows",
        drawDistanceMeters = 96f,
        maxDrawnObjects = 750,
        lodFactor = 1.0f,
        dynamicResolutionEnabled = true,
        dynamicResolutionMinScale = 0.65f,
        shadowDetail = 0,
        shadowResolutionScale = 0.75f,
        glowOn = false,
        bounceLightLevel = 0,
        adaptiveExposure = false,
        dynamicSkyIbl = true,
        gpuSkinningEnabled = true,
        vramBudgetMb = 192,
        maxTextureDimension = 512,
        maxAvatarComplexity = 80_000,
        antiAliasingMode = AntiAliasingMode.FXAA,
        ssaoQuality = SsaoQuality.LOW,
        ssrEnabled = false,
        maxFilamentLocalLights = 10,
        maxGlesLocalLights = 4,
        maxParticles = 512,
        maxWeatherDrops = 384,
        anisotropyLevel = 2f,
        keepWorldSceneInBackground = false,
        predictiveTexturePreloading = true,
        auroraGodRaysEnabled = false,
        auroraSkyEnabled = false,
        labelRes = R.string.enum_graphics_preset_low_mid,
        shortLabelRes = R.string.enum_graphics_preset_low_mid_short_label,
        summaryRes = R.string.enum_graphics_preset_low_mid_summary,
    ),
    MID(
        level = 2,
        key = "mid",
        label = "Mid",
        shortLabel = "Mid",
        summary = "128m draw · 1000 objects · 1.25x LOD · sun shadows · glow & SSAO",
        drawDistanceMeters = 128f,
        maxDrawnObjects = 1000,
        lodFactor = 1.25f,
        dynamicResolutionEnabled = true,
        dynamicResolutionMinScale = 0.70f,
        shadowDetail = 1,
        shadowResolutionScale = 0.75f,
        glowOn = true,
        bounceLightLevel = 0,
        adaptiveExposure = false,
        dynamicSkyIbl = true,
        gpuSkinningEnabled = true,
        vramBudgetMb = 256,
        maxTextureDimension = 512,
        maxAvatarComplexity = 120_000,
        antiAliasingMode = AntiAliasingMode.FXAA,
        ssaoQuality = SsaoQuality.MEDIUM,
        ssrEnabled = false,
        maxFilamentLocalLights = 16,
        maxGlesLocalLights = 6,
        maxParticles = 1024,
        maxWeatherDrops = 640,
        anisotropyLevel = 4f,
        labelRes = R.string.enum_graphics_preset_mid,
        shortLabelRes = R.string.enum_graphics_preset_mid_short_label,
        summaryRes = R.string.enum_graphics_preset_mid_summary,
    ),
    MID_HIGH(
        level = 3,
        key = "mid_high",
        label = "Mid-High",
        shortLabel = "Mid-High",
        summary = "160m draw · 1300 objects · 1.5x LOD · crisp sun shadows · SSAO",
        drawDistanceMeters = 160f,
        maxDrawnObjects = 1300,
        lodFactor = 1.5f,
        dynamicResolutionEnabled = true,
        dynamicResolutionMinScale = 0.75f,
        shadowDetail = 1,
        shadowResolutionScale = 1.0f,
        glowOn = true,
        bounceLightLevel = 1,
        adaptiveExposure = true,
        dynamicSkyIbl = true,
        gpuSkinningEnabled = true,
        vramBudgetMb = 320,
        maxTextureDimension = 512,
        maxAvatarComplexity = 160_000,
        antiAliasingMode = AntiAliasingMode.FXAA,
        ssaoQuality = SsaoQuality.MEDIUM,
        ssrEnabled = false,
        maxFilamentLocalLights = 20,
        maxGlesLocalLights = 7,
        maxParticles = 1280,
        maxWeatherDrops = 768,
        anisotropyLevel = 4f,
        labelRes = R.string.enum_graphics_preset_mid_high,
        shortLabelRes = R.string.enum_graphics_preset_mid_high_short_label,
        summaryRes = R.string.enum_graphics_preset_mid_high_summary,
    ),
    HIGH(
        level = 4,
        key = "high",
        label = "High",
        shortLabel = "High",
        summary = "224m draw · 1600 objects · 2.0x LOD · TAA · High SSAO · SSR",
        drawDistanceMeters = 224f,
        maxDrawnObjects = 1600,
        lodFactor = 2.0f,
        dynamicResolutionEnabled = false,
        dynamicResolutionMinScale = 0.85f,
        shadowDetail = 2,
        shadowResolutionScale = 1.0f,
        glowOn = true,
        bounceLightLevel = 1,
        adaptiveExposure = true,
        dynamicSkyIbl = true,
        gpuSkinningEnabled = true,
        vramBudgetMb = 512,
        maxTextureDimension = 1024,
        maxAvatarComplexity = 200_000,
        antiAliasingMode = AntiAliasingMode.TAA,
        ssaoQuality = SsaoQuality.HIGH,
        ssrEnabled = true,
        maxFilamentLocalLights = 24,
        maxGlesLocalLights = 8,
        maxParticles = 1536,
        maxWeatherDrops = 1024,
        anisotropyLevel = 8f,
        terrainTriplanarEnabled = true,
        labelRes = R.string.enum_graphics_preset_high,
        shortLabelRes = R.string.enum_graphics_preset_high_short_label,
        summaryRes = R.string.enum_graphics_preset_high_summary,
    ),
    HIGH_ULTRA(
        level = 5,
        key = "high_ultra",
        label = "High-Ultra",
        shortLabel = "High+",
        summary = "320m draw · 2000 objects · 2.5x LOD · TAA · High SSAO · SSR",
        drawDistanceMeters = 320f,
        maxDrawnObjects = 2000,
        lodFactor = 2.5f,
        dynamicResolutionEnabled = false,
        dynamicResolutionMinScale = 0.90f,
        shadowDetail = 2,
        shadowResolutionScale = 1.25f,
        glowOn = true,
        bounceLightLevel = 2,
        adaptiveExposure = true,
        dynamicSkyIbl = true,
        gpuSkinningEnabled = true,
        vramBudgetMb = 768,
        maxTextureDimension = 1024,
        maxAvatarComplexity = 260_000,
        antiAliasingMode = AntiAliasingMode.TAA,
        ssaoQuality = SsaoQuality.HIGH,
        ssrEnabled = true,
        maxFilamentLocalLights = 24,
        maxGlesLocalLights = 8,
        maxParticles = 1536,
        maxWeatherDrops = 1024,
        anisotropyLevel = 8f,
        terrainTriplanarEnabled = true,
        labelRes = R.string.enum_graphics_preset_high_ultra,
        shortLabelRes = R.string.enum_graphics_preset_high_ultra_short_label,
        summaryRes = R.string.enum_graphics_preset_high_ultra_summary,
    ),
    ULTRA(
        level = 6,
        key = "ultra",
        label = "Ultra",
        shortLabel = "Ultra",
        summary = "512m draw · 2500 objects · 4.0x LOD · max shadows, TAA, SSAO & SSR",
        drawDistanceMeters = 512f,
        maxDrawnObjects = 2500,
        lodFactor = 4.0f,
        dynamicResolutionEnabled = false,
        dynamicResolutionMinScale = 1.0f,
        shadowDetail = 2,
        shadowResolutionScale = 1.5f,
        glowOn = true,
        bounceLightLevel = 2,
        adaptiveExposure = true,
        dynamicSkyIbl = true,
        gpuSkinningEnabled = true,
        vramBudgetMb = 1024,
        maxTextureDimension = 1024,
        maxAvatarComplexity = 350_000,
        antiAliasingMode = AntiAliasingMode.TAA,
        ssaoQuality = SsaoQuality.HIGH,
        ssrEnabled = true,
        maxFilamentLocalLights = 24,
        maxGlesLocalLights = 8,
        maxParticles = 1536,
        maxWeatherDrops = 1024,
        anisotropyLevel = 8f,
        terrainTriplanarEnabled = true,
        labelRes = R.string.enum_graphics_preset_ultra,
        shortLabelRes = R.string.enum_graphics_preset_ultra_short_label,
        summaryRes = R.string.enum_graphics_preset_ultra_summary,
    ),
    ;

    fun toSnapshot(): GraphicsQualitySnapshot = GraphicsQualitySnapshot(
        drawDistanceMeters = drawDistanceMeters,
        maxDrawnObjects = maxDrawnObjects,
        lodFactor = lodFactor,
        dynamicResolutionEnabled = dynamicResolutionEnabled,
        shadowDetail = shadowDetail,
        shadowResolutionScale = shadowResolutionScale,
        glowOn = glowOn,
        bounceLightLevel = bounceLightLevel,
        adaptiveExposure = adaptiveExposure,
        dynamicSkyIbl = dynamicSkyIbl,
        gpuSkinningEnabled = gpuSkinningEnabled,
        vramBudgetMb = vramBudgetMb,
        maxTextureDimension = maxTextureDimension,
        maxAvatarComplexity = maxAvatarComplexity,
        antiAliasingMode = antiAliasingMode,
        ssaoQuality = ssaoQuality,
        ssrEnabled = ssrEnabled,
        keepWorldSceneInBackground = keepWorldSceneInBackground,
        predictiveTexturePreloading = predictiveTexturePreloading,
        auroraGodRaysEnabled = auroraGodRaysEnabled,
        auroraSkyEnabled = auroraSkyEnabled,
        pbrMaterialsEnabled = pbrMaterialsEnabled,
    )

    companion object {
        val RECOMMENDED: GraphicsPreset = MID

        fun byLevel(level: Int): GraphicsPreset = entries[level.coerceIn(0, entries.lastIndex)]

        fun byKey(key: String?): GraphicsPreset = when (key?.lowercase()) {
            "balanced" -> MID
            else -> entries.firstOrNull { it.key.equals(key, ignoreCase = true) } ?: RECOMMENDED
        }
    }
}

/**
 * Complete snapshot of all Second Life–style 3D graphics settings for preset matching,
 * user-saved custom presets (Firestorm / SL Viewer parity), and live diagnostics.
 */
data class GraphicsQualitySnapshot(
    val drawDistanceMeters: Float,
    val maxDrawnObjects: Int,
    val lodFactor: Float,
    val dynamicResolutionEnabled: Boolean,
    val shadowDetail: Int,
    val shadowResolutionScale: Float,
    val glowOn: Boolean,
    val bounceLightLevel: Int = 0,
    val adaptiveExposure: Boolean = false,
    val dynamicSkyIbl: Boolean,
    val gpuSkinningEnabled: Boolean,
    val vramBudgetMb: Int,
    val maxAvatarComplexity: Int,
    val antiAliasingMode: AntiAliasingMode = AntiAliasingMode.DEFAULT,
    val ssaoQuality: SsaoQuality = SsaoQuality.DEFAULT,
    val ssrEnabled: Boolean = false,
    val maxTextureDimension: Int = WorldRenderOptimization.DEFAULT_MAX_TEXTURE_DIMENSION,
    val keepWorldSceneInBackground: Boolean = true,
    val predictiveTexturePreloading: Boolean = true,
    val auroraGodRaysEnabled: Boolean = true,
    val auroraSkyEnabled: Boolean = true,
    val pbrMaterialsEnabled: Boolean = true,
) {
    fun clamped(): GraphicsQualitySnapshot = copy(
        drawDistanceMeters = WorldRenderOptimization.clampDrawDistance(drawDistanceMeters),
        maxDrawnObjects = WorldRenderOptimization.clampMaxObjects(maxDrawnObjects),
        lodFactor = WorldRenderOptimization.clampLodFactor(lodFactor),
        shadowDetail = shadowDetail.coerceIn(0, 2),
        shadowResolutionScale = shadowResolutionScale.coerceIn(0.5f, 1.5f),
        bounceLightLevel = bounceLightLevel.coerceIn(0, 2),
        vramBudgetMb = vramBudgetMb.coerceIn(64, 1024),
        maxAvatarComplexity = maxAvatarComplexity.coerceIn(20_000, 350_000),
        maxTextureDimension = WorldRenderOptimization.clampMaxTextureDimension(maxTextureDimension),
    )

    fun approxEquals(other: GraphicsQualitySnapshot): Boolean = abs(drawDistanceMeters - other.drawDistanceMeters) < 1f &&
        maxDrawnObjects == other.maxDrawnObjects &&
        abs(lodFactor - other.lodFactor) < 0.05f &&
        dynamicResolutionEnabled == other.dynamicResolutionEnabled &&
        shadowDetail == other.shadowDetail &&
        abs(shadowResolutionScale - other.shadowResolutionScale) < 0.05f &&
        glowOn == other.glowOn &&
        bounceLightLevel == other.bounceLightLevel &&
        adaptiveExposure == other.adaptiveExposure &&
        dynamicSkyIbl == other.dynamicSkyIbl &&
        gpuSkinningEnabled == other.gpuSkinningEnabled &&
        vramBudgetMb == other.vramBudgetMb &&
        maxAvatarComplexity == other.maxAvatarComplexity &&
        antiAliasingMode == other.antiAliasingMode &&
        ssaoQuality == other.ssaoQuality &&
        ssrEnabled == other.ssrEnabled &&
        maxTextureDimension == other.maxTextureDimension &&
        keepWorldSceneInBackground == other.keepWorldSceneInBackground &&
        predictiveTexturePreloading == other.predictiveTexturePreloading &&
        auroraGodRaysEnabled == other.auroraGodRaysEnabled &&
        auroraSkyEnabled == other.auroraSkyEnabled &&
        pbrMaterialsEnabled == other.pbrMaterialsEnabled
}

/**
 * A user-saved named graphics preset (e.g., "Clubbing", "Photography", "Sailing"),
 * mirroring Second Life / Firestorm's Save/Load Graphics Preset workflow.
 */
data class SavedGraphicsPreset(
    val name: String,
    val snapshot: GraphicsQualitySnapshot,
)

/** Pure JSON codec for persisting user-saved graphics presets in SharedPreferences. */
object SavedGraphicsPresetCodec {
    const val MAX_SAVED_PRESETS = 12
    const val MAX_PRESET_NAME_LENGTH = 32

    private val presetCodecJson = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    @Serializable
    private data class SavedGraphicsPresetDto(
        val name: String = "",
        val draw: Double = WorldRenderOptimization.DEFAULT_DRAW_DISTANCE_METERS.toDouble(),
        val objs: Int = WorldRenderOptimization.DEFAULT_DRAWN_OBJECTS,
        val lod: Double = WorldRenderOptimization.DEFAULT_LOD_FACTOR.toDouble(),
        val dynRes: Boolean = true,
        val shadows: Int = 1,
        val shadowScale: Double = 1.0,
        val glow: Boolean = true,
        val bounce: Int = 0,
        val adaptExp: Boolean = false,
        val skyIbl: Boolean = true,
        val gpuSkin: Boolean = true,
        val vram: Int = 256,
        val arc: Int = 120_000,
        val aa: String = AntiAliasingMode.DEFAULT.key,
        val ssao: String = SsaoQuality.DEFAULT.key,
        val ssr: Boolean = false,
        val maxTexDim: Int = WorldRenderOptimization.DEFAULT_MAX_TEXTURE_DIMENSION,
        val bgScene: Boolean = true,
        val preloadTex: Boolean = true,
        val auroraGodRays: Boolean = true,
        val auroraSky: Boolean = true,
        val pbrMaterials: Boolean = true,
    )

    fun sanitizeName(raw: String): String = raw.trim().replace(Regex("\\s+"), " ").take(MAX_PRESET_NAME_LENGTH)

    fun encode(presets: List<SavedGraphicsPreset>): String {
        val dtos = presets.take(MAX_SAVED_PRESETS).map { preset ->
            val s = preset.snapshot.clamped()
            SavedGraphicsPresetDto(
                name = sanitizeName(preset.name),
                draw = s.drawDistanceMeters.toDouble(),
                objs = s.maxDrawnObjects,
                lod = s.lodFactor.toDouble(),
                dynRes = s.dynamicResolutionEnabled,
                shadows = s.shadowDetail,
                shadowScale = s.shadowResolutionScale.toDouble(),
                glow = s.glowOn,
                bounce = s.bounceLightLevel,
                adaptExp = s.adaptiveExposure,
                skyIbl = s.dynamicSkyIbl,
                gpuSkin = s.gpuSkinningEnabled,
                vram = s.vramBudgetMb,
                arc = s.maxAvatarComplexity,
                aa = s.antiAliasingMode.key,
                ssao = s.ssaoQuality.key,
                ssr = s.ssrEnabled,
                maxTexDim = s.maxTextureDimension,
                bgScene = s.keepWorldSceneInBackground,
                preloadTex = s.predictiveTexturePreloading,
                auroraGodRays = s.auroraGodRaysEnabled,
                auroraSky = s.auroraSkyEnabled,
                pbrMaterials = s.pbrMaterialsEnabled,
            )
        }
        return presetCodecJson.encodeToString(ListSerializer(SavedGraphicsPresetDto.serializer()), dtos)
    }

    fun decode(raw: String?): List<SavedGraphicsPreset> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            val arr = presetCodecJson.parseToJsonElement(raw) as? JsonArray ?: return emptyList()
            val out = ArrayList<SavedGraphicsPreset>(arr.size)
            for (elem in arr) {
                if (elem !is JsonObject) continue
                val dto = runCatching {
                    presetCodecJson.decodeFromJsonElement(SavedGraphicsPresetDto.serializer(), elem)
                }.getOrNull() ?: continue
                val name = sanitizeName(dto.name)
                if (name.isEmpty()) continue
                val snap = GraphicsQualitySnapshot(
                    drawDistanceMeters = dto.draw.toFloat(),
                    maxDrawnObjects = dto.objs,
                    lodFactor = dto.lod.toFloat(),
                    dynamicResolutionEnabled = dto.dynRes,
                    shadowDetail = dto.shadows,
                    shadowResolutionScale = dto.shadowScale.toFloat(),
                    glowOn = dto.glow,
                    bounceLightLevel = dto.bounce,
                    adaptiveExposure = dto.adaptExp,
                    dynamicSkyIbl = dto.skyIbl,
                    gpuSkinningEnabled = dto.gpuSkin,
                    vramBudgetMb = dto.vram,
                    maxAvatarComplexity = dto.arc,
                    antiAliasingMode = AntiAliasingMode.byKey(dto.aa),
                    ssaoQuality = SsaoQuality.byKey(dto.ssao),
                    ssrEnabled = dto.ssr,
                    maxTextureDimension = dto.maxTexDim,
                    keepWorldSceneInBackground = dto.bgScene,
                    predictiveTexturePreloading = dto.preloadTex,
                    auroraGodRaysEnabled = dto.auroraGodRays,
                    auroraSkyEnabled = dto.auroraSky,
                    pbrMaterialsEnabled = dto.pbrMaterials,
                ).clamped()
                out += SavedGraphicsPreset(name = name, snapshot = snap)
            }
            out.take(MAX_SAVED_PRESETS)
        }.getOrDefault(emptyList())
    }
}

/**
 * Filament `ColorGrading.Builder` LUT precision tier selected for 3D post-processing.
 *
 * - [MEDIUM]: 32³ 10-bit integer LUT — fallback under Battery Saver or thermal throttling.
 * - [HIGH]: 32³ 16-bit floating-point LUT — default precision to prevent EEP twilight banding.
 * - [ULTRA]: 64³ 16-bit floating-point LUT — highest precision when Phototools grading is active.
 */
enum class ColorGradingLutQuality {
    MEDIUM,
    HIGH,
    ULTRA,
}

/**
 * Target display output color space for the Android window and Filament color grading pipeline.
 */
enum class DisplayOutputColorSpace {
    SRGB,
    DISPLAY_P3,
}

/**
 * Pure, JVM-testable heuristics for mobile Filament 3D rendering optimization:
 * shadow-caster filtering, SL-standard bounds clamping, preset matching, and dynamic resolution scale.
 */
object WorldRenderOptimization {

    /**
     * Resolved Filament `ColorGrading` LUT quality, display output color space, and temporal
     * dithering policy for [WorldRenderer] and [app.linkpoint.viewer.MainActivity].
     */
    data class ColorGradingOutputProfile(
        val lutQuality: ColorGradingLutQuality,
        val outputColorSpace: DisplayOutputColorSpace,
        val wideColorGamutEnabled: Boolean,
        val temporalDitheringEnabled: Boolean,
    )

    /**
     * Exact immutable key of fields consumed by Filament's `ColorGrading.Builder`.
     *
     * Excludes bloom, Depth of Field, and view-level post flags so non-grading edits never trigger
     * a synchronous 3D LUT rebuild on the render thread.
     */
    data class ColorGradingBuildKey(
        val toneMapper: ToneMapperCurve,
        val exposureEv: Float,
        val contrast: Float,
        val saturation: Float,
        val temperature: Float,
        val tint: Float,
        val shadowsBalance: Float,
        val midtonesBalance: Float,
        val highlightsBalance: Float,
        val lutQuality: ColorGradingLutQuality,
        val wideColorGamutEnabled: Boolean,
    ) {
        /**
         * Returns `true` when all color-grading look parameters match [other], ignoring LUT
         * precision and display gamut mapping.
         */
        fun hasSameGradingInputs(other: ColorGradingBuildKey): Boolean = toneMapper == other.toneMapper &&
            exposureEv == other.exposureEv &&
            contrast == other.contrast &&
            saturation == other.saturation &&
            temperature == other.temperature &&
            tint == other.tint &&
            shadowsBalance == other.shadowsBalance &&
            midtonesBalance == other.midtonesBalance &&
            highlightsBalance == other.highlightsBalance
    }

    /** Settle delay before promoting an interactive `HIGH` 32³ LUT edit to `ULTRA` 64³. */
    const val COLOR_GRADING_ULTRA_SETTLE_WINDOW_NANOS: Long = 200_000_000L

    fun buildColorGradingKey(
        grade: ResolvedCinematicGrade,
        lutQuality: ColorGradingLutQuality,
        wideColorGamutEnabled: Boolean,
    ): ColorGradingBuildKey = ColorGradingBuildKey(
        toneMapper = grade.toneMapper,
        exposureEv = grade.exposureEv,
        contrast = grade.contrast,
        saturation = grade.saturation,
        temperature = grade.temperature,
        tint = grade.tint,
        shadowsBalance = grade.shadowsBalance,
        midtonesBalance = grade.midtonesBalance,
        highlightsBalance = grade.highlightsBalance,
        lutQuality = lutQuality,
        wideColorGamutEnabled = wideColorGamutEnabled,
    )

    /**
     * Cap interactive color-grading drags to [ColorGradingLutQuality.HIGH] (32³) while inputs are
     * changing frame-to-frame, promoting to [ColorGradingLutQuality.ULTRA] (64³) once inputs remain
     * stable past [settleWindowNanos].
     *
     * - First-frame initialization (`!hasAppliedColorGrading`) builds immediately at
     *   [requestedLutQuality] without waiting for the settle window.
     * - Never promotes [ColorGradingLutQuality.MEDIUM] or [ColorGradingLutQuality.HIGH].
     */
    fun resolveInteractiveColorGradingLutQuality(
        requestedLutQuality: ColorGradingLutQuality,
        hasAppliedColorGrading: Boolean,
        nowNanos: Long,
        lastGradingInputChangeNanos: Long?,
        settleWindowNanos: Long = COLOR_GRADING_ULTRA_SETTLE_WINDOW_NANOS,
    ): ColorGradingLutQuality {
        if (requestedLutQuality != ColorGradingLutQuality.ULTRA) {
            return requestedLutQuality
        }
        if (!hasAppliedColorGrading || lastGradingInputChangeNanos == null) {
            return ColorGradingLutQuality.ULTRA
        }
        val elapsedNanos = nowNanos - lastGradingInputChangeNanos
        return if (elapsedNanos < 0L || elapsedNanos >= settleWindowNanos) {
            ColorGradingLutQuality.ULTRA
        } else {
            ColorGradingLutQuality.HIGH
        }
    }

    /**
     * Resolve Filament `ColorGrading.Builder` LUT precision, output color space, and temporal
     * dithering policy.
     *
     * - Falls back to [ColorGradingLutQuality.MEDIUM] and disables temporal dithering whenever
     *   in-app Battery Saver, OS Power Save mode, constrained hardware tier, or thermal throttling /
     *   headroom pressure is active.
     * - Otherwise upgrades LUT precision to [ColorGradingLutQuality.ULTRA] when Phototools grading
     *   is active or [ColorGradingLutQuality.HIGH] for normal EEP/world rendering, with temporal
     *   dithering enabled.
     * - Always resolves [DisplayOutputColorSpace.SRGB] and `wideColorGamutEnabled = false` on
     *   Filament 1.82.0 because Filament's `ColorGrading` always outputs `Rec709-sRGB-D65` and does
     *   not expose native Display P3 output in its Android bindings. Keeping [displayWideColorGamut]
     *   and [DisplayOutputColorSpace.DISPLAY_P3] lets future Filament versions re-enable P3 cleanly.
     */
    @Suppress("UNUSED_PARAMETER")
    fun resolveColorGradingOutputProfile(
        phototoolsGradingActive: Boolean,
        displayWideColorGamut: Boolean,
        batterySaverEnabled: Boolean = false,
        osPowerSaveMode: Boolean = false,
        thermalThrottling: Boolean = false,
        thermalTier: ThermalHeadroomTier = ThermalHeadroomTier.NORMAL,
        deviceTier: DeviceTier = DeviceTier.STANDARD,
    ): ColorGradingOutputProfile {
        val throttled =
            deviceTier == DeviceTier.CONSTRAINED ||
                batterySaverEnabled ||
                osPowerSaveMode ||
                thermalThrottling ||
                thermalTier != ThermalHeadroomTier.NORMAL
        if (throttled) {
            return ColorGradingOutputProfile(
                lutQuality = ColorGradingLutQuality.MEDIUM,
                outputColorSpace = DisplayOutputColorSpace.SRGB,
                wideColorGamutEnabled = false,
                temporalDitheringEnabled = false,
            )
        }
        val lutQuality = if (phototoolsGradingActive) {
            ColorGradingLutQuality.ULTRA
        } else {
            ColorGradingLutQuality.HIGH
        }
        return ColorGradingOutputProfile(
            lutQuality = lutQuality,
            outputColorSpace = DisplayOutputColorSpace.SRGB,
            wideColorGamutEnabled = false,
            temporalDitheringEnabled = true,
        )
    }

    /**
     * Decide whether `WorldRenderer.syncGlow` must set `qualityPostDirty = true` so
     * `syncQualityPostOptions` re-applies anti-aliasing, dithering, shadow, SSAO, and SSR options.
     *
     * Returns `true` only when [nextColorGradingProfile], [nextBloomEnabled], [nextViewDithering],
     * or [nextQualityRequiresPost] changed from the previously applied values.
     */
    fun shouldMarkQualityPostDirtyAfterGlowSync(
        previousColorGradingProfile: ColorGradingOutputProfile?,
        nextColorGradingProfile: ColorGradingOutputProfile,
        previousBloomEnabled: Boolean,
        nextBloomEnabled: Boolean,
        previousViewDithering: FilamentDithering?,
        nextViewDithering: FilamentDithering,
        previousQualityRequiresPost: Boolean,
        nextQualityRequiresPost: Boolean,
    ): Boolean = previousColorGradingProfile != nextColorGradingProfile ||
        previousBloomEnabled != nextBloomEnabled ||
        previousViewDithering != nextViewDithering ||
        previousQualityRequiresPost != nextQualityRequiresPost

    const val MIN_DRAW_DISTANCE_METERS = 32f
    const val MAX_DRAW_DISTANCE_METERS = 512f
    const val DEFAULT_DRAW_DISTANCE_METERS = 128f
    const val MIN_EFFECTIVE_DRAW_DISTANCE_FLOOR_METERS = 64f

    const val MIN_DRAWN_OBJECTS = 300
    const val MAX_DRAWN_OBJECTS = 2500
    const val DEFAULT_DRAWN_OBJECTS = 1000
    const val MIN_EFFECTIVE_DRAWN_OBJECTS_FLOOR = 150

    const val MIN_LOD_FACTOR = 0.5f
    const val MAX_LOD_FACTOR = 4.0f
    const val DEFAULT_LOD_FACTOR = 1.25f

    const val MIN_ANISOTROPY_LEVEL = 0f
    const val MAX_ANISOTROPY_LEVEL = 8f
    const val THERMAL_PRE_THROTTLE_MAX_ANISOTROPY_LEVEL = 4f

    fun clampAnisotropyLevel(level: Float): Float = if (level.isNaN()) MIN_ANISOTROPY_LEVEL else level.coerceIn(MIN_ANISOTROPY_LEVEL, MAX_ANISOTROPY_LEVEL)

    /**
     * Resolve the effective hardware anisotropic filtering level (`0f..8f`) from the active
     * [preset], Battery Saver toggle, thermal headroom/throttling state, [deviceTier],
     * [conserveMode], and [gpuOverloaded] load policy:
     * - Battery Saver, thermal throttling, [DeviceTier.CONSTRAINED], [conserveMode], or
     *   [gpuOverloaded] drops anisotropy to `0f`.
     * - [ThermalHeadroomTier.PRE_THROTTLE] caps anisotropy at `4f`.
     * - Otherwise returns [GraphicsPreset.anisotropyLevel] clamped to `0f..8f`.
     */
    fun resolveAnisotropyLevel(
        preset: GraphicsPreset,
        batterySaverEnabled: Boolean = false,
        thermalTier: ThermalHeadroomTier = ThermalHeadroomTier.NORMAL,
        thermalThrottling: Boolean = false,
        deviceTier: DeviceTier = DeviceTier.STANDARD,
        conserveMode: Boolean = false,
        gpuOverloaded: Boolean = false,
    ): Float {
        if (
            batterySaverEnabled ||
            thermalThrottling ||
            thermalTier == ThermalHeadroomTier.THROTTLED ||
            deviceTier == DeviceTier.CONSTRAINED ||
            conserveMode ||
            gpuOverloaded
        ) {
            return MIN_ANISOTROPY_LEVEL
        }
        val base = clampAnisotropyLevel(preset.anisotropyLevel)
        return when (thermalTier) {
            ThermalHeadroomTier.PRE_THROTTLE -> minOf(base, THERMAL_PRE_THROTTLE_MAX_ANISOTROPY_LEVEL)
            else -> base
        }
    }

    val TEXTURE_RESOLUTION_TIERS: List<Int> = listOf(128, 256, 512, 1024)
    const val DEFAULT_MAX_TEXTURE_DIMENSION = 512

    fun clampMaxTextureDimension(dimension: Int): Int = when {
        dimension <= 128 -> 128
        dimension <= 256 -> 256
        dimension <= 512 -> 512
        else -> 1024
    }

    const val DEFAULT_DYNAMIC_RES_MIN_SCALE = 0.70f
    const val BATTERY_SAVER_TARGET_FPS = 30
    const val BATTERY_SAVER_FRAME_INTERVAL_NS = 1_000_000_000L / BATTERY_SAVER_TARGET_FPS
    const val BATTERY_SAVER_FRAME_TOLERANCE_NS = 2_000_000L
    const val BATTERY_SAVER_MIN_RES_SCALE = 0.50f
    const val BATTERY_SAVER_MAX_RES_SCALE = 0.72f
    const val PIP_TARGET_FPS = 30
    const val PIP_MIN_RES_SCALE = 0.50f
    const val PIP_MAX_RES_SCALE = 0.65f
    const val THERMAL_PRE_THROTTLE_MAX_RES_SCALE = 0.90f
    const val THERMAL_PROTECT_MIN_RES_SCALE = BATTERY_SAVER_MIN_RES_SCALE
    const val THERMAL_PROTECT_MAX_RES_SCALE = BATTERY_SAVER_MAX_RES_SCALE
    const val SHADOW_MAX_CASTER_DISTANCE = 96f
    const val SHADOW_TINY_OBJECT_RADIUS = 0.28f
    const val SHADOW_TINY_OBJECT_MAX_DISTANCE = 28f
    const val SHADOW_MIN_OPAQUE_ALPHA = 0.35f
    const val SCREEN_SIZE_CULL_MIN_PX_HIGH_END = 1.5f
    const val SCREEN_SIZE_CULL_MIN_PX_STANDARD = 2.0f
    const val SCREEN_SIZE_CULL_MIN_PX_CONSTRAINED = 3.0f
    const val SCREEN_SIZE_CULL_MIN_PX_PRE_THROTTLE = 3.0f
    const val SCREEN_SIZE_CULL_MIN_PX_THROTTLED = 4.0f
    const val AVATAR_SKIN_BASE_CPU_DISTANCE_METERS = 48f
    const val AVATAR_SKIN_BASE_GPU_DISTANCE_METERS = 96f
    const val AVATAR_SKIN_MIN_CPU_DISTANCE_METERS = 16f
    const val AVATAR_SKIN_MIN_GPU_DISTANCE_METERS = 24f
    const val AVATAR_SKIN_CONSTRAINED_SCALE = 0.75f
    const val AVATAR_SKIN_CONSERVE_SCALE = 0.75f
    const val AVATAR_SKIN_BATTERY_SAVER_SCALE = 0.65f
    const val STREAMING_SYNC_INTERVAL_NS = 120_000_000L
    const val IDLE_SYNC_INTERVAL_NS = 500_000_000L
    const val PRIORITY_AVATAR_RANGE_METERS = 32f

    /** Default Filament FSR 1.0 RCAS sharpening strength (`[0, 1]`, 0 = off, 1 = sharpest). */
    const val DEFAULT_FSR_SHARPNESS = 0.2f

    /**
     * Default Filament 1.81.1 `TemporalAntiAliasingOptions.upscaling` factor when TAA and
     * dynamic resolution run together (`1.0f` = off, `> 1.0f` = active TAA upscaling; 1.25x = 80% scale).
     */
    const val DEFAULT_TAA_UPSCALING_FACTOR = 1.25f

    /** Neutral `TemporalAntiAliasingOptions.upscaling` factor (TAA upscaling disabled). */
    const val DISABLED_TAA_UPSCALING_FACTOR = 1.0f

    /**
     * Filament `TemporalAntiAliasingOptions.feedback` when rigid-object motion vectors are active
     * (92% history retention — sharper than 0.12f while avoiding excessive ghosting on skinned avatars).
     */
    const val DEFAULT_TAA_FEEDBACK_WITH_MOTION_VECTORS = 0.08f

    /**
     * Filament's default `TemporalAntiAliasingOptions.feedback` used whenever motion vectors are
     * unavailable (feature level < 1, stereo active, or TAA disabled) so moving objects do not smear.
     */
    const val DEFAULT_TAA_FEEDBACK_WITHOUT_MOTION_VECTORS = 0.12f

    /** Resolved Filament dynamic-resolution scaling profile for the active graphics + power mode. */
    data class RenderResolutionProfile(
        val enabled: Boolean,
        val minScale: Float,
        val maxScale: Float,
        val highQualityUpscaling: Boolean,
        val capOptionalPostFx: Boolean = false,
        val upscalingQuality: FilamentQualityLevel = if (highQualityUpscaling) FilamentQualityLevel.ULTRA else FilamentQualityLevel.LOW,
        val upscalingSharpness: Float = if (highQualityUpscaling) DEFAULT_FSR_SHARPNESS else 0f,
    )

    /**
     * Resolved Filament 1.81.1 anti-aliasing, TAA upscaling, SSAO, Screen-Space Reflections, and
     * screen-space guard-band profile for [WorldRenderer.syncQualityPostOptions], gated by
     * Battery Saver, thermal throttling, dynamic sky IBL, and post-processing state.
     */
    data class QualityPostOptionsProfile(
        val fxaaEnabled: Boolean,
        val taaEnabled: Boolean,
        val msaaSampleCount: Int,
        val ssaoQuality: SsaoQuality,
        val ssaoEnabled: Boolean,
        val ssaoResolution: Float,
        val ssaoRadius: Float,
        val ssaoIntensity: Float,
        val ssaoBilateralThreshold: Float,
        val ssrEnabled: Boolean,
        val ssrThickness: Float,
        val ssrBias: Float,
        val ssrMaxDistance: Float,
        val ssrStride: Float,
        val requiresPostProcessing: Boolean,
        val taaUpscalingEnabled: Boolean = false,
        val taaUpscalingFactor: Float = DISABLED_TAA_UPSCALING_FACTOR,
        val taaMotionVectorsEnabled: Boolean = false,
        val taaFeedback: Float = DEFAULT_TAA_FEEDBACK_WITHOUT_MOTION_VECTORS,
        val guardBandEnabled: Boolean = false,
        val hdrColorBufferQuality: FilamentQualityLevel = FilamentQualityLevel.MEDIUM,
        val ssaoUpsampling: FilamentQualityLevel = FilamentQualityLevel.LOW,
        val ssaoBentNormals: Boolean = false,
        val ssaoSsctEnabled: Boolean = false,
        val terrainTriplanarEnabled: Boolean = false,
        val taaPlan: FilamentTaaQualityPlan = FilamentTaaQualityPlan.DISABLED,
    ) {
        val taaPreventFlickering: Boolean
            get() = taaPlan.preventFlickering

        val taaBoxType: FilamentTaaBoxType
            get() = taaPlan.boxType

        val taaVarianceGamma: Float
            get() = taaPlan.varianceGamma

        val taaDepthDisocclusion: Boolean
            get() = taaPlan.depthDisocclusion

        val taaSharpness: Float
            get() = taaPlan.sharpness
    }

    /**
     * Resolve safe Filament 1.81.1 AA, TAA upscaling, HDR color buffer precision, SSAO, SSR, and
     * guard-band options for the active graphics settings and power/thermal envelope.
     *
     * - Automatically disables SSAO, TAA, TAA upscaling, MSAA, SSR, and the screen-space guard
     *   band, and steps HDR color buffer precision down to `MEDIUM` (`R11F_G11F_B10F`), when
     *   [batterySaverEnabled], [gpuOverloaded], or [thermalThrottling] is active or on
     *   `DeviceTier.CONSTRAINED` to protect mobile frame pacing and memory bandwidth.
     * - Enables SSR only when [dynamicSkyIbl] is also active so reflection rays have an IBL fallback.
     * - Enables TAA upscaling ([DEFAULT_TAA_UPSCALING_FACTOR]) when both TAA and
     *   [dynamicResolutionActive] are active and [fsrUpscalingActive] is `false`. When FSR 1.0
     *   `ULTRA` dynamic-resolution upscaling is already active, TAA stays at
     *   [DISABLED_TAA_UPSCALING_FACTOR] (`1.0f`) anti-aliasing only so spatial and temporal
     *   upscaling passes never stack on the same Filament `View`.
     * - Enables bilateral SSAO upsampling (`HIGH`) whenever SSAO runs at `0.5f` resolution, enables
     *   bent normals on unthrottled `SsaoQuality.HIGH` presets (`4..6`), and enables SSCT contact
     *   shadows on unthrottled `HIGH_ULTRA` and `ULTRA` presets (`5..6`) on non-constrained tiers.
     * - Enables the screen-space guard band whenever Bloom, SSAO, or SSR is active (and not
     *   throttled) to prevent dark SSAO edge halos, clipped SSR reflections, and bloom edge falloff.
     * - Sets [QualityPostOptionsProfile.requiresPostProcessing] whenever TAA or SSR is enabled so
     *   `WorldRenderer.syncGlow()` keeps `view.isPostProcessingEnabled = true` with a neutral
     *   `ToneMapper.Linear()`.
     * - When [postProcessingActive] is `false` and TAA was requested (without throttling), falls back
     *   to 4x MSAA so Filament never runs TAA without an active post-processing pass.
     */
    fun resolveQualityPostOptions(
        antiAliasingMode: AntiAliasingMode,
        ssaoQuality: SsaoQuality,
        ssrEnabled: Boolean,
        dynamicSkyIbl: Boolean,
        postProcessingActive: Boolean = true,
        batterySaverEnabled: Boolean = false,
        thermalThrottling: Boolean = false,
        dynamicResolutionActive: Boolean = false,
        fsrUpscalingActive: Boolean = false,
        bloomEnabled: Boolean = false,
        deviceTier: DeviceTier = DeviceTier.STANDARD,
        gpuOverloaded: Boolean = false,
        presetLevel: Int = when (ssaoQuality) {
            SsaoQuality.OFF -> GraphicsPreset.LOW.level
            SsaoQuality.LOW -> GraphicsPreset.LOW_MID.level
            SsaoQuality.MEDIUM -> GraphicsPreset.MID.level
            SsaoQuality.HIGH -> GraphicsPreset.HIGH.level
        },
        motionVectorsSupported: Boolean = true,
        stereoActive: Boolean = false,
        fxaaSupported: Boolean = true,
        postProcessingSupported: Boolean = true,
        directionalContactShadowsActive: Boolean = presetLevel.coerceIn(0, GraphicsPreset.ULTRA.level) >= GraphicsPreset.HIGH.level,
    ): QualityPostOptionsProfile {
        val tierPolicy = RenderTierPolicy.forTier(deviceTier)
        // Publish #646: on software OpenGL ES renderers Filament's post-processing
        // programs (FXAA, blitLow) abort the process at compile time, so treat the
        // whole quality-post stage as throttled off there: SSAO/SSR/TAA/MSAA and
        // the guard band all resolve off, which also closes every final-blit path
        // (MSAA resolve, guard-band viewport mismatch, SSR/refraction history).
        val throttled = batterySaverEnabled ||
            gpuOverloaded ||
            thermalThrottling ||
            !tierPolicy.allowHeavyPostAndAa ||
            !postProcessingSupported
        val clampedPresetLevel = presetLevel.coerceIn(0, GraphicsPreset.ULTRA.level)
        val effectiveSsao = if (throttled) SsaoQuality.OFF else ssaoQuality
        val ssrPlan = FilamentRenderPolicy.resolveSsrQuality(
            presetLevel = clampedPresetLevel,
            ssrRequested = ssrEnabled && postProcessingSupported,
            dynamicSkyIbl = dynamicSkyIbl,
            batterySaver = batterySaverEnabled,
            gpuOverloaded = gpuOverloaded,
            thermalThrottling = thermalThrottling,
            deviceTier = deviceTier,
        )
        val effectiveSsr = ssrPlan.enabled

        val hdrColorBufferQuality = if (
            !throttled &&
            clampedPresetLevel >= GraphicsPreset.HIGH.level &&
            tierPolicy.hdrColorBufferQuality >= FilamentQualityLevel.HIGH
        ) {
            FilamentQualityLevel.HIGH
        } else {
            FilamentQualityLevel.MEDIUM
        }

        val wantTaa = !throttled && antiAliasingMode == AntiAliasingMode.TAA
        val requiresPost = wantTaa || effectiveSsr

        val taaMotionVectorsEnabled = wantTaa && postProcessingActive && motionVectorsSupported && !stereoActive
        val taaPlan = FilamentRenderPolicy.resolveTaaQuality(
            presetLevel = clampedPresetLevel,
            taaRequested = wantTaa,
            postProcessingActive = postProcessingActive,
            dynamicResolutionActive = dynamicResolutionActive,
            fsrUpscalingActive = fsrUpscalingActive,
            motionVectorsEnabled = taaMotionVectorsEnabled,
            batterySaver = batterySaverEnabled,
            gpuOverloaded = gpuOverloaded,
            thermalThrottling = thermalThrottling,
            deviceTier = deviceTier,
        )
        val taaEnabled = taaPlan.enabled
        val taaUpscalingEnabled = taaEnabled && taaPlan.upscaling > DISABLED_TAA_UPSCALING_FACTOR
        val taaUpscalingFactor = taaPlan.upscaling
        val taaFeedback = taaPlan.feedback
        // FXAA is the lightweight AA kept under throttling, but it must never be
        // enabled where Filament's FXAA program cannot compile: on software OpenGL ES
        // renderers (SwiftShader/emulator) compilation aborts the whole process
        // (Publish #645), so callers pass fxaaSupported = false there and the view
        // falls back to AntiAliasing.NONE instead of crashing.
        val fxaaEnabled = fxaaSupported && postProcessingSupported &&
            antiAliasingMode == AntiAliasingMode.FXAA
        val msaaSampleCount = when {
            throttled -> 1
            antiAliasingMode == AntiAliasingMode.MSAA_4X -> 4
            wantTaa && !postProcessingActive -> 4
            else -> 1
        }

        val ssaoEnabled = effectiveSsao != SsaoQuality.OFF
        val guardBandEnabled = !throttled && postProcessingActive && (bloomEnabled || ssaoEnabled || effectiveSsr)
        val ssaoResolution = when (effectiveSsao) {
            SsaoQuality.HIGH -> 1.0f
            SsaoQuality.OFF, SsaoQuality.LOW, SsaoQuality.MEDIUM -> 0.5f
        }
        val ssaoUpsampling = if (ssaoEnabled && ssaoResolution < 1.0f) {
            FilamentQualityLevel.HIGH
        } else {
            FilamentQualityLevel.LOW
        }
        val ssaoBentNormals = !throttled &&
            effectiveSsao == SsaoQuality.HIGH &&
            clampedPresetLevel >= GraphicsPreset.HIGH.level
        val ssaoSsctEnabled = !throttled &&
            effectiveSsao == SsaoQuality.HIGH &&
            clampedPresetLevel >= GraphicsPreset.HIGH_ULTRA.level &&
            deviceTier != DeviceTier.CONSTRAINED &&
            !directionalContactShadowsActive
        val terrainTriplanarEnabled = !throttled &&
            clampedPresetLevel >= GraphicsPreset.HIGH.level
        val ssaoRadius = when (effectiveSsao) {
            SsaoQuality.OFF, SsaoQuality.LOW -> 0.30f
            SsaoQuality.MEDIUM -> 0.35f
            SsaoQuality.HIGH -> 0.40f
        }
        val ssaoIntensity = when (effectiveSsao) {
            SsaoQuality.OFF -> 0f
            SsaoQuality.LOW -> 0.85f
            SsaoQuality.MEDIUM -> 1.0f
            SsaoQuality.HIGH -> 1.15f
        }
        val ssaoBilateralThreshold = when (effectiveSsao) {
            SsaoQuality.OFF, SsaoQuality.MEDIUM -> 0.05f
            SsaoQuality.LOW -> 0.08f
            SsaoQuality.HIGH -> 0.04f
        }

        return QualityPostOptionsProfile(
            fxaaEnabled = fxaaEnabled,
            taaEnabled = taaEnabled,
            msaaSampleCount = msaaSampleCount,
            ssaoQuality = effectiveSsao,
            ssaoEnabled = ssaoEnabled,
            ssaoResolution = ssaoResolution,
            ssaoRadius = ssaoRadius,
            ssaoIntensity = ssaoIntensity,
            ssaoBilateralThreshold = ssaoBilateralThreshold,
            ssrEnabled = ssrPlan.enabled,
            ssrThickness = ssrPlan.thickness,
            ssrBias = ssrPlan.bias,
            ssrMaxDistance = ssrPlan.maxDistance,
            ssrStride = ssrPlan.stride,
            requiresPostProcessing = requiresPost,
            taaUpscalingEnabled = taaUpscalingEnabled,
            taaUpscalingFactor = taaUpscalingFactor,
            taaMotionVectorsEnabled = taaMotionVectorsEnabled,
            taaFeedback = taaFeedback,
            guardBandEnabled = guardBandEnabled,
            hdrColorBufferQuality = hdrColorBufferQuality,
            ssaoUpsampling = ssaoUpsampling,
            ssaoBentNormals = ssaoBentNormals,
            ssaoSsctEnabled = ssaoSsctEnabled,
            terrainTriplanarEnabled = terrainTriplanarEnabled,
            taaPlan = taaPlan,
        )
    }

    /**
     * Resolve a single consistent Filament view dithering mode shared between `syncGlow()` and
     * `syncQualityPostOptions()` so a constrained or throttled `NONE` setting is never overwritten
     * back to `TEMPORAL`.
     */
    fun resolveViewDithering(
        viewQualityDithering: FilamentDithering,
        colorGradingTemporalDitheringEnabled: Boolean,
    ): FilamentDithering = if (
        viewQualityDithering == FilamentDithering.TEMPORAL && colorGradingTemporalDitheringEnabled
    ) {
        FilamentDithering.TEMPORAL
    } else {
        FilamentDithering.NONE
    }

    /**
     * Resolve whether Filament's main View post-processing stage should be enabled for the active
     * pass and view configuration (bloom, color grading, depth of field, TAA/SSR, view-level
     * features such as dynamic resolution, FXAA, or temporal dithering, or linear world shader
     * output that requires Filament's post-processing `ColorGrading` stage for linear-to-sRGB
     * encoding even when all optional passes are off).
     */
    fun resolveMainViewPostProcessingEnabled(
        bloomEnabled: Boolean,
        colorGradingActive: Boolean,
        dofEnabled: Boolean,
        taaOrSsrRequired: Boolean,
        filamentViewRequiresPostProcessing: Boolean,
        linearOutputRequiresSrgbEncode: Boolean = true,
        postProcessingSupported: Boolean = true,
    ): Boolean = postProcessingSupported && (
        bloomEnabled ||
            colorGradingActive ||
            dofEnabled ||
            taaOrSsrRequired ||
            filamentViewRequiresPostProcessing ||
            linearOutputRequiresSrgbEncode
        )

    fun clampDrawDistance(meters: Float): Float = meters.coerceIn(MIN_DRAW_DISTANCE_METERS, MAX_DRAW_DISTANCE_METERS)

    /**
     * Apply a governor [drawDistanceScale] to the user's configured [userDrawDistanceMeters]
     * without mutating the saved preference, clamping above [MIN_EFFECTIVE_DRAW_DISTANCE_FLOOR_METERS]
     * (64 m) whenever the user's draw distance is at least 64 m so nearby avatars and terrain
     * never disappear.
     */
    fun resolveEffectiveDrawDistanceMeters(
        userDrawDistanceMeters: Float,
        drawDistanceScale: Float,
    ): Float {
        val clampedUser = clampDrawDistance(userDrawDistanceMeters)
        val safeScale = drawDistanceScale.coerceIn(0.1f, 1.0f)
        if (safeScale >= 0.999f) return clampedUser
        val floor = minOf(clampedUser, MIN_EFFECTIVE_DRAW_DISTANCE_FLOOR_METERS)
        return (clampedUser * safeScale).coerceAtLeast(floor)
    }

    fun clampMaxObjects(count: Int): Int = count.coerceIn(MIN_DRAWN_OBJECTS, MAX_DRAWN_OBJECTS)

    /**
     * Apply a governor [drawnObjectsScale] to the user's configured [userMaxDrawnObjects]
     * without mutating the saved preference, clamping above [MIN_EFFECTIVE_DRAWN_OBJECTS_FLOOR]
     * (150) so nearby avatars and foreground geometry remain visible under load.
     */
    fun resolveEffectiveMaxDrawnObjects(
        userMaxDrawnObjects: Int,
        drawnObjectsScale: Float,
    ): Int {
        val clampedUser = clampMaxObjects(userMaxDrawnObjects)
        val safeScale = if (drawnObjectsScale.isNaN()) 1.0f else drawnObjectsScale.coerceIn(0.1f, 1.0f)
        if (safeScale >= 0.999f) return clampedUser
        val floor = minOf(clampedUser, MIN_EFFECTIVE_DRAWN_OBJECTS_FLOOR)
        return (clampedUser * safeScale).roundToInt().coerceAtLeast(floor)
    }

    /**
     * Resolve the active runtime Avatar Rendering Cost (ARC) ceiling from the user's configured
     * [userMaxAvatarComplexity], the governor's [avatarComplexityScale], and active [deviceTier],
     * without mutating persisted preferences.
     *
     * - Values `<= 0` represent unlimited (`0`) and are preserved unchanged.
     * - Under [DeviceTier.CONSTRAINED], the base ceiling is capped at
     *   [DeviceTierDefaults.CONSTRAINED.maxAvatarComplexity] (`35,000`).
     * - Any positive scaled ceiling is floored at [AvatarComplexity.MIN_COMPLEXITY_LIMIT] (`15,000`).
     */
    fun resolveEffectiveMaxAvatarComplexity(
        userMaxAvatarComplexity: Int,
        avatarComplexityScale: Float,
        deviceTier: DeviceTier = DeviceTier.STANDARD,
    ): Int {
        if (userMaxAvatarComplexity <= 0) return 0
        val clampedUser = userMaxAvatarComplexity.coerceIn(
            AvatarComplexity.MIN_COMPLEXITY_LIMIT,
            AvatarComplexity.MAX_COMPLEXITY_LIMIT,
        )
        val tierCapped = if (deviceTier == DeviceTier.CONSTRAINED) {
            minOf(clampedUser, DeviceTierDefaults.CONSTRAINED.maxAvatarComplexity)
        } else {
            clampedUser
        }
        val safeScale = if (avatarComplexityScale.isNaN()) {
            1.0f
        } else {
            avatarComplexityScale.coerceIn(0.1f, 1.0f)
        }
        if (safeScale >= 0.999f) return tierCapped
        return (tierCapped * safeScale)
            .roundToInt()
            .coerceAtLeast(AvatarComplexity.MIN_COMPLEXITY_LIMIT)
    }

    /**
     * Recompute the effective ARC ceiling and invoke [onChanged] when it differs from
     * [previousEffectiveCeiling] (ignoring an uninitialized sentinel of [Int.MIN_VALUE]).
     */
    inline fun reconcileEffectiveMaxAvatarComplexity(
        previousEffectiveCeiling: Int,
        userMaxAvatarComplexity: Int,
        avatarComplexityScale: Float,
        deviceTier: DeviceTier,
        onChanged: (Int) -> Unit,
    ): Int {
        val next = resolveEffectiveMaxAvatarComplexity(
            userMaxAvatarComplexity = userMaxAvatarComplexity,
            avatarComplexityScale = avatarComplexityScale,
            deviceTier = deviceTier,
        )
        if (previousEffectiveCeiling != Int.MIN_VALUE && next != previousEffectiveCeiling) {
            onChanged(next)
        }
        return next
    }

    fun clampLodFactor(factor: Float): Float = factor.coerceIn(MIN_LOD_FACTOR, MAX_LOD_FACTOR)

    /**
     * Decide whether an object should cast shadows into the sun/projector shadow maps.
     *
     * Skips shadow casting for:
     * - HUD prims (no lights in the HUD scene)
     * - Distant objects beyond the practical CSM shadow horizon
     * - Tiny props (`radius < 0.28m`) beyond 28m that contribute sub-texel shadow noise
     * - Fully transparent / glass prims where all known faces use PBR [AlphaMode.BLEND] or
     *   legacy alpha < 0.35 (when PBR alpha mode is unknown/uncached, falls back to legacy alpha)
     */
    fun shouldCastShadows(
        obj: SimObject,
        hud: Boolean,
        distanceMeters: Float,
        boundingRadiusMeters: Float,
        drawDistanceMeters: Float,
        pbrAlphaModeForFace: ((Int) -> AlphaMode?)? = null,
    ): Boolean {
        if (hud) return false
        if (obj.isAvatar) return distanceMeters <= SHADOW_MAX_CASTER_DISTANCE
        val maxShadowDist = minOf(drawDistanceMeters * 0.65f, SHADOW_MAX_CASTER_DISTANCE)
        if (distanceMeters > maxShadowDist) return false
        if (boundingRadiusMeters < SHADOW_TINY_OBJECT_RADIUS && distanceMeters > SHADOW_TINY_OBJECT_MAX_DISTANCE) {
            return false
        }
        val te = obj.textures
        if (obj.pcode == PCode.PRIM && (te != null || pbrAlphaModeForFace != null)) {
            val defaultAlpha = te?.default?.color?.getOrElse(3) { 1f } ?: 1f
            val explicit = te?.explicitFaces.orEmpty()
            val materialCount = obj.materialIds.size

            fun legacyFaceShadowing(faceIndex: Int): Boolean {
                val alpha = te?.face(faceIndex)?.color?.getOrElse(3) { 1f } ?: 1f
                return alpha >= SHADOW_MIN_OPAQUE_ALPHA
            }

            fun faceShadowing(faceIndex: Int): Boolean {
                val pbrMode = pbrAlphaModeForFace?.invoke(faceIndex)
                return if (pbrMode != null) {
                    pbrMode != AlphaMode.BLEND
                } else {
                    legacyFaceShadowing(faceIndex)
                }
            }

            val hasShadowingFace = when {
                materialCount > 0 -> {
                    var found = false
                    for (idx in 0 until materialCount) {
                        if (faceShadowing(idx)) {
                            found = true
                            break
                        }
                    }
                    if (!found && explicit.isNotEmpty()) {
                        found = explicit.any { idx -> idx >= materialCount && faceShadowing(idx) }
                    }
                    found
                }

                pbrAlphaModeForFace == null -> {
                    if (explicit.isEmpty()) {
                        defaultAlpha >= SHADOW_MIN_OPAQUE_ALPHA
                    } else {
                        defaultAlpha >= SHADOW_MIN_OPAQUE_ALPHA || explicit.any { idx -> legacyFaceShadowing(idx) }
                    }
                }

                explicit.isEmpty() -> faceShadowing(0)

                else -> {
                    if (explicit.any { idx -> faceShadowing(idx) }) {
                        true
                    } else {
                        val defaultProbeFace = (0..explicit.size).first { it !in explicit }
                        val defaultPbrMode = pbrAlphaModeForFace(defaultProbeFace)
                        if (defaultPbrMode != null) {
                            defaultPbrMode != AlphaMode.BLEND
                        } else {
                            defaultAlpha >= SHADOW_MIN_OPAQUE_ALPHA
                        }
                    }
                }
            }
            if (!hasShadowingFace) return false
        }
        return true
    }

    /**
     * Resolve the minimum projected screen-space diameter (in pixels) below which distant world
     * objects and non-self avatar attachments are culled by [app.linkpoint.viewer.world.shared.SharedSceneCuller].
     *
     * Scales monotonically with hardware capability and power/thermal pressure:
     * - `HIGH_END` normal: `1.5 px`
     * - `STANDARD` normal: `2.0 px`
     * - `CONSTRAINED` or `ThermalHeadroomTier.PRE_THROTTLE`: `3.0 px`
     * - `ThermalHeadroomTier.THROTTLED` or Battery Saver: `4.0 px`
     */
    fun resolveScreenSizeCullMinPx(
        deviceTier: DeviceTier = DeviceTier.STANDARD,
        thermalTier: ThermalHeadroomTier = ThermalHeadroomTier.NORMAL,
        batterySaverEnabled: Boolean = false,
    ): Float {
        if (batterySaverEnabled || thermalTier == ThermalHeadroomTier.THROTTLED) {
            return SCREEN_SIZE_CULL_MIN_PX_THROTTLED
        }
        val tierBase = when (deviceTier) {
            DeviceTier.HIGH_END -> SCREEN_SIZE_CULL_MIN_PX_HIGH_END
            DeviceTier.STANDARD -> SCREEN_SIZE_CULL_MIN_PX_STANDARD
            DeviceTier.CONSTRAINED -> SCREEN_SIZE_CULL_MIN_PX_CONSTRAINED
        }
        return when (thermalTier) {
            ThermalHeadroomTier.PRE_THROTTLE -> maxOf(tierBase, SCREEN_SIZE_CULL_MIN_PX_PRE_THROTTLE)
            else -> tierBase
        }
    }

    /** Resolved CPU and GPU avatar skinning cutoff distances for the active device, budget, and power state. */
    data class AvatarSkinDistances(
        val cpuDistanceMeters: Float,
        val gpuDistanceMeters: Float,
    ) {
        val cpuDistanceSq: Float
            get() = cpuDistanceMeters * cpuDistanceMeters

        val gpuDistanceSq: Float
            get() = gpuDistanceMeters * gpuDistanceMeters

        fun activeDistanceMeters(gpuSkinningEnabled: Boolean): Float = if (gpuSkinningEnabled) gpuDistanceMeters else cpuDistanceMeters
    }

    /**
     * Resolve effective CPU and GPU avatar skinning distance limits from hardware tier, adaptive
     * frame governor budget tier, Battery Saver state, and active draw distance.
     *
     * - Normal `STANDARD` and `HIGH_END` sessions without `BudgetTier.CONSERVE` or Battery Saver
     *   retain the full 48 m CPU and 96 m GPU limits when draw distance permits.
     * - `DeviceTier.CONSTRAINED`, `BudgetTier.CONSERVE`, and `batterySaverEnabled` scale both
     *   limits down while preserving minimum floors (16 m CPU / 24 m GPU, bounded by
     *   [drawDistanceMeters]) so nearby avatars stay animated.
     * - Both resolved distances are clamped to [drawDistanceMeters].
     */
    fun resolveAvatarSkinDistances(
        deviceTier: DeviceTier = DeviceTier.STANDARD,
        budgetTier: AdaptiveFrameGovernor.BudgetTier = AdaptiveFrameGovernor.BudgetTier.FULL,
        batterySaverEnabled: Boolean = false,
        drawDistanceMeters: Float = DEFAULT_DRAW_DISTANCE_METERS,
        baseCpuDistanceMeters: Float = AVATAR_SKIN_BASE_CPU_DISTANCE_METERS,
        baseGpuDistanceMeters: Float = AVATAR_SKIN_BASE_GPU_DISTANCE_METERS,
    ): AvatarSkinDistances {
        val safeBaseCpu = if (baseCpuDistanceMeters.isFinite()) {
            baseCpuDistanceMeters.coerceAtLeast(0f)
        } else {
            AVATAR_SKIN_BASE_CPU_DISTANCE_METERS
        }
        val safeBaseGpu = if (baseGpuDistanceMeters.isFinite()) {
            baseGpuDistanceMeters.coerceAtLeast(safeBaseCpu)
        } else {
            maxOf(AVATAR_SKIN_BASE_GPU_DISTANCE_METERS, safeBaseCpu)
        }
        val safeDrawDistance = if (drawDistanceMeters.isFinite()) {
            drawDistanceMeters.coerceAtLeast(0f)
        } else {
            safeBaseGpu
        }
        var scale = 1.0f
        if (deviceTier == DeviceTier.CONSTRAINED) {
            scale *= AVATAR_SKIN_CONSTRAINED_SCALE
        }
        if (budgetTier == AdaptiveFrameGovernor.BudgetTier.CONSERVE) {
            scale *= AVATAR_SKIN_CONSERVE_SCALE
        }
        if (batterySaverEnabled) {
            scale *= AVATAR_SKIN_BATTERY_SAVER_SCALE
        }
        val cpuFloor = minOf(AVATAR_SKIN_MIN_CPU_DISTANCE_METERS, safeBaseCpu, safeDrawDistance)
        val gpuFloor = minOf(AVATAR_SKIN_MIN_GPU_DISTANCE_METERS, safeBaseGpu, safeDrawDistance)
        val cpu = (safeBaseCpu * scale).coerceAtLeast(cpuFloor).coerceAtMost(safeDrawDistance)
        val gpu = (safeBaseGpu * scale).coerceAtLeast(gpuFloor).coerceAtMost(safeDrawDistance)
        return AvatarSkinDistances(
            cpuDistanceMeters = cpu,
            gpuDistanceMeters = maxOf(gpu, cpu),
        )
    }

    /**
     * Resolve the minimum dynamic-resolution scale factor for Filament's `DynamicResolutionOptions`.
     * Lower draw/object budgets scale slightly more aggressively under GPU load.
     */
    fun dynamicResolutionMinScale(drawDistanceMeters: Float, maxDrawnObjects: Int): Float = when {
        drawDistanceMeters <= 104f || maxDrawnObjects <= 750 -> 0.60f
        drawDistanceMeters >= 220f && maxDrawnObjects >= 1600 -> 0.80f
        else -> DEFAULT_DYNAMIC_RES_MIN_SCALE
    }

    /**
     * Resolve the active 3D render resolution profile for Filament.
     *
     * - When [pictureInPictureMode] is active: caps 3D render resolution at [PIP_MAX_RES_SCALE]
     *   (65% linear) with a floor of [PIP_MIN_RES_SCALE] (50%), lightweight upscaling, and optional
     *   post-FX capped to minimize battery and thermal draw while multitasking.
     * - [ThermalHeadroomTier.NORMAL]: full quality and target refresh rate (respecting user dynamic-res toggle).
     * - [ThermalHeadroomTier.PRE_THROTTLE] (`0.75f..0.90f`): steps down dynamic resolution ceiling by 10%
     *   ([THERMAL_PRE_THROTTLE_MAX_RES_SCALE]) and caps optional post-FX before OS throttling triggers.
     * - [ThermalHeadroomTier.THROTTLED] (`>= 0.90f` or `THERMAL_STATUS_MODERATE`) or [batterySaverEnabled]:
     *   engages full thermal/eco protection capped at [THERMAL_PROTECT_MAX_RES_SCALE] (72% linear / ~52%
     *   fragment fill-rate) with a floor of [THERMAL_PROTECT_MIN_RES_SCALE] (50%), lightweight upscaling,
     *   and optional post-FX capped.
     */
    fun resolveRenderResolutionProfile(
        dynamicResolutionEnabled: Boolean,
        drawDistanceMeters: Float,
        maxDrawnObjects: Int,
        batterySaverEnabled: Boolean,
        pictureInPictureMode: Boolean = false,
        thermalTier: ThermalHeadroomTier = ThermalHeadroomTier.NORMAL,
        governorMaxScale: Float = 1.0f,
        governorMinScale: Float? = null,
        deviceTier: DeviceTier = DeviceTier.STANDARD,
        gameMode: AndroidGameMode = AndroidGameMode.UNSUPPORTED,
        dynamicResolutionSupported: Boolean = true,
    ): RenderResolutionProfile {
        // Publish #646: dynamic-resolution upscaling schedules Filament's
        // blitLow/SGSR/FSR post-processing programs, which abort on software
        // OpenGL ES renderers; render at native scale there instead. This gate
        // wins over PiP, thermal, battery, tier-forced, and governor scaling.
        if (!dynamicResolutionSupported) {
            return RenderResolutionProfile(
                enabled = false,
                minScale = 1.0f,
                maxScale = 1.0f,
                highQualityUpscaling = false,
                capOptionalPostFx = true,
            )
        }
        val tierPolicy = RenderTierPolicy.forTier(deviceTier)
        val tierConstrained = tierPolicy.forceDynamicResolution
        val clampedGovMax = governorMaxScale.coerceIn(0.50f, 1.0f)
        val baseMin = dynamicResolutionMinScale(drawDistanceMeters, maxDrawnObjects)
        val tierBaseMin = if (tierConstrained) minOf(baseMin, tierPolicy.dynamicResMinScale) else baseMin
        val effectiveBatteryEco = batterySaverEnabled || gameMode == AndroidGameMode.BATTERY
        return when {
            pictureInPictureMode -> RenderResolutionProfile(
                enabled = true,
                minScale = PIP_MIN_RES_SCALE,
                maxScale = minOf(PIP_MAX_RES_SCALE, tierPolicy.dynamicResMaxScale),
                highQualityUpscaling = false,
                capOptionalPostFx = true,
            )

            effectiveBatteryEco || thermalTier == ThermalHeadroomTier.THROTTLED -> {
                val effectiveMax = minOf(THERMAL_PROTECT_MAX_RES_SCALE, clampedGovMax, tierPolicy.dynamicResMaxScale)
                val effectiveMin = minOf(
                    THERMAL_PROTECT_MIN_RES_SCALE,
                    governorMinScale?.coerceIn(0.50f, effectiveMax) ?: THERMAL_PROTECT_MIN_RES_SCALE,
                ).coerceAtMost(effectiveMax)
                RenderResolutionProfile(
                    enabled = true,
                    minScale = effectiveMin,
                    maxScale = effectiveMax,
                    highQualityUpscaling = false,
                    capOptionalPostFx = true,
                )
            }

            thermalTier == ThermalHeadroomTier.PRE_THROTTLE -> {
                val effectiveMax = minOf(THERMAL_PRE_THROTTLE_MAX_RES_SCALE, clampedGovMax, tierPolicy.dynamicResMaxScale)
                val effectiveMin = minOf(
                    tierBaseMin,
                    governorMinScale?.coerceIn(0.50f, effectiveMax) ?: tierBaseMin,
                ).coerceAtMost(effectiveMax)
                RenderResolutionProfile(
                    enabled = true,
                    minScale = effectiveMin,
                    maxScale = effectiveMax,
                    highQualityUpscaling = tierPolicy.allowHighQualityUpscaling &&
                        effectiveMax > THERMAL_PROTECT_MAX_RES_SCALE,
                    capOptionalPostFx = true,
                )
            }

            tierConstrained -> {
                val effectiveMax = minOf(clampedGovMax, tierPolicy.dynamicResMaxScale)
                val effectiveMin = minOf(
                    tierBaseMin,
                    governorMinScale?.coerceIn(0.50f, effectiveMax) ?: tierBaseMin,
                ).coerceAtMost(effectiveMax)
                RenderResolutionProfile(
                    enabled = true,
                    minScale = effectiveMin,
                    maxScale = effectiveMax,
                    highQualityUpscaling = tierPolicy.allowHighQualityUpscaling,
                    capOptionalPostFx = tierPolicy.capOptionalPostFx,
                )
            }

            else -> {
                val governorScalingActive = clampedGovMax < 0.999f
                val effectiveMin = if (governorScalingActive && governorMinScale != null) {
                    minOf(baseMin, governorMinScale.coerceIn(0.50f, clampedGovMax))
                } else {
                    baseMin.coerceAtMost(clampedGovMax)
                }
                RenderResolutionProfile(
                    enabled = dynamicResolutionEnabled || governorScalingActive,
                    minScale = effectiveMin,
                    maxScale = clampedGovMax,
                    highQualityUpscaling = clampedGovMax > THERMAL_PROTECT_MAX_RES_SCALE,
                    capOptionalPostFx = governorScalingActive,
                )
            }
        }
    }

    /**
     * Pure frame-pacing gate for [android.view.Choreographer.FrameCallback].
     *
     * When [batterySaverEnabled] is `true`, skips intermediate display vsyncs so 3D scene
     * updates and Filament rendering stay capped at [BATTERY_SAVER_TARGET_FPS] (30 FPS) across
     * 60 Hz, 90 Hz, and 120 Hz mobile displays. Uses a 2 ms tolerance so normal vsync jitter
     * does not drop steady 60 Hz pacing to 20 FPS.
     */
    fun shouldRenderFrame(
        frameTimeNanos: Long,
        lastRenderedFrameNanos: Long,
        batterySaverEnabled: Boolean,
        capturingCubemap: Boolean = false,
    ): Boolean {
        if (!batterySaverEnabled || capturingCubemap || lastRenderedFrameNanos == 0L) return true
        val elapsedNs = frameTimeNanos - lastRenderedFrameNanos
        if (elapsedNs < 0L) return true
        return elapsedNs >= (BATTERY_SAVER_FRAME_INTERVAL_NS - BATTERY_SAVER_FRAME_TOLERANCE_NS)
    }

    /**
     * Detect which SL [GraphicsPreset] matches the current settings, or `null` if customized.
     */
    fun matchingPreset(snapshot: GraphicsQualitySnapshot): GraphicsPreset? = GraphicsPreset.entries.firstOrNull { preset ->
        abs(preset.drawDistanceMeters - snapshot.drawDistanceMeters) < 1f &&
            preset.maxDrawnObjects == snapshot.maxDrawnObjects &&
            abs(preset.lodFactor - snapshot.lodFactor) < 0.05f &&
            preset.dynamicResolutionEnabled == snapshot.dynamicResolutionEnabled &&
            preset.shadowDetail == snapshot.shadowDetail &&
            preset.glowOn == snapshot.glowOn &&
            preset.dynamicSkyIbl == snapshot.dynamicSkyIbl &&
            preset.antiAliasingMode == snapshot.antiAliasingMode &&
            preset.ssaoQuality == snapshot.ssaoQuality &&
            preset.ssrEnabled == snapshot.ssrEnabled &&
            preset.maxTextureDimension == snapshot.maxTextureDimension
    }

    /**
     * Estimate the nearest SL quality slider step (0..6) for display when settings are customized.
     */
    fun nearestPresetLevel(snapshot: GraphicsQualitySnapshot): Int {
        matchingPreset(snapshot)?.let { return it.level }
        var best = GraphicsPreset.MID
        var bestScore = Float.MAX_VALUE
        for (p in GraphicsPreset.entries) {
            val score =
                abs(p.drawDistanceMeters - snapshot.drawDistanceMeters) / 64f +
                    abs(p.maxDrawnObjects - snapshot.maxDrawnObjects) / 400f +
                    abs(p.lodFactor - snapshot.lodFactor) * 1.2f +
                    abs(p.shadowDetail - snapshot.shadowDetail) * 1.6f +
                    (if (p.dynamicSkyIbl == snapshot.dynamicSkyIbl) 0f else 1.2f) +
                    (if (p.glowOn == snapshot.glowOn) 0f else 0.8f) +
                    (if (p.dynamicResolutionEnabled == snapshot.dynamicResolutionEnabled) 0f else 0.6f) +
                    (if (p.antiAliasingMode == snapshot.antiAliasingMode) 0f else 0.5f) +
                    abs(p.ssaoQuality.ordinal - snapshot.ssaoQuality.ordinal) * 0.4f +
                    (if (p.ssrEnabled == snapshot.ssrEnabled) 0f else 0.6f) +
                    (if (p.maxTextureDimension == snapshot.maxTextureDimension) 0f else 0.5f)
            if (score < bestScore) {
                bestScore = score
                best = p
            }
        }
        return best.level
    }

    /**
     * Streaming priority tier for 3D scene candidate ordering:
     * - `0`: Own avatar and own body attachments (always stream/build first)
     * - `1`: Nearby other avatars and their body attachments (within [PRIORITY_AVATAR_RANGE_METERS])
     * - `2`: World prims/meshes and distant avatars
     */
    fun avatarStreamingPriorityTier(
        isAvatar: Boolean,
        isSelfAvatar: Boolean,
        isBodyAttachment: Boolean,
        isSelfAttachment: Boolean,
        distSq: Float,
    ): Int {
        if (isSelfAvatar || isSelfAttachment) return 0
        if ((isAvatar || isBodyAttachment) && distSq <= PRIORITY_AVATAR_RANGE_METERS * PRIORITY_AVATAR_RANGE_METERS) {
            return 1
        }
        return 2
    }

    /** Scene-sync polling interval: faster while meshes or textures are still streaming in. */
    fun syncIntervalNanos(hasPendingStreams: Boolean): Long = if (hasPendingStreams) STREAMING_SYNC_INTERVAL_NS else IDLE_SYNC_INTERVAL_NS

    /**
     * Filament material shader path selected for a single non-avatar face from [ResolvedFaceAlpha],
     * shared identically by [WorldRenderer] and [faceRequiresCpuSkinning] so GPU skinning
     * eligibility and material-instance dispatch can never diverge.
     */
    enum class FilamentFaceShader {
        HIDDEN,
        OPAQUE_LIT,
        MASKED_LIT,
        BLEND_LIT,
        UNLIT_OPAQUE,
        UNLIT_MASK,
        UNLIT_BLEND,
    }

    /**
     * Map [resolvedAlpha] plus [fullbright], [glow], [hud], and [allowLitBlend] to the exact
     * Filament shader path.
     *
     * Static and GPU-skinned faces share the same canonical core materials (`prim_lit`,
     * `prim_lit_mask`, `prim_lit_blend`, `prim`, `prim_mask`, `prim_blend`) because Filament
     * compiles GPU skinning variants into every `vertexDomain : object` material automatically.
     *
     * - HUD faces always use the unlit HUD path (`prim`, `prim_mask`, or `prim_blend`).
     * - `HIDDEN` faces use masked discard (`prim_lit_mask`).
     * - `OPAQUE` faces use `prim_lit` unless `fullbright` forces unlit opaque (`prim`).
     * - `MASK` faces use `prim_lit_mask` (including glowing masks via `uGlow` emissive additive)
     *   unless `fullbright` routes them to the unlit masked shader (`prim_mask`).
     * - `BLEND` faces route to `prim_lit_blend` when not `fullbright` and [allowLitBlend] is true,
     *   falling back to `prim_blend` otherwise (e.g. fullbright faces or Battery Saver / Low-tier
     *   overdraw budget override).
     */
    fun selectFilamentFaceShader(
        resolvedAlpha: ResolvedFaceAlpha,
        fullbright: Boolean,
        glow: Float = 0f,
        hud: Boolean = false,
        allowLitBlend: Boolean = true,
        allowLit: Boolean = true,
    ): FilamentFaceShader {
        if (hud) {
            return when {
                resolvedAlpha.isBlended -> FilamentFaceShader.UNLIT_BLEND
                resolvedAlpha.isMasked -> FilamentFaceShader.UNLIT_MASK
                else -> FilamentFaceShader.UNLIT_OPAQUE
            }
        }
        return when (resolvedAlpha.kind) {
            ResolvedAlphaKind.HIDDEN -> FilamentFaceShader.HIDDEN

            ResolvedAlphaKind.OPAQUE ->
                if (fullbright || !allowLit) FilamentFaceShader.UNLIT_OPAQUE else FilamentFaceShader.OPAQUE_LIT

            ResolvedAlphaKind.MASK ->
                if (fullbright || !allowLit) FilamentFaceShader.UNLIT_MASK else FilamentFaceShader.MASKED_LIT

            ResolvedAlphaKind.BLEND ->
                if (!fullbright && allowLit && allowLitBlend) FilamentFaceShader.BLEND_LIT else FilamentFaceShader.UNLIT_BLEND
        }
    }

    /**
     * Whether a single rigged mesh face requires CPU skinning.
     *
     * Uses the shared [AlphaResolver] and [selectFilamentFaceShader] policy so GPU skinning
     * eligibility agrees with [WorldRenderer] for every combination of `isBom`, glTF PBR
     * [AlphaMode], and legacy [LegacyAlphaMode]. A face only falls back to CPU skinning when
     * the specific skinned shader variant it needs failed to compile or is unavailable.
     */
    fun faceRequiresCpuSkinning(
        fullbright: Boolean,
        alpha: Float,
        isInvisible: Boolean,
        isBom: Boolean,
        textureHasAlpha: Boolean,
        textureFullyTransparent: Boolean,
        alphaMode: AlphaMode? = null,
        glow: Float = 0f,
        hasMaskedSkinnedShader: Boolean = true,
        hasUnlitSkinnedShader: Boolean = true,
        legacyAlphaMode: LegacyAlphaMode? = null,
        legacyAlphaCutoff: Float = 0f,
        pbrAlphaCutoff: Float = 0.5f,
        hasBlendSkinnedShader: Boolean = true,
        allowLitBlend: Boolean = true,
    ): Boolean {
        val resolvedAlpha = AlphaResolver.resolve(
            hud = false,
            isInvisibleTexture = isInvisible,
            faceAlpha = alpha,
            isBom = isBom,
            textureHasAlpha = textureHasAlpha,
            textureFullyTransparent = textureFullyTransparent,
            pbrAlphaMode = alphaMode,
            pbrAlphaCutoff = pbrAlphaCutoff,
            legacyAlphaMode = legacyAlphaMode,
            legacyAlphaCutoff = legacyAlphaCutoff,
        )
        return when (
            selectFilamentFaceShader(
                resolvedAlpha,
                fullbright = fullbright,
                glow = glow,
                hud = false,
                allowLitBlend = allowLitBlend,
            )
        ) {
            FilamentFaceShader.HIDDEN, FilamentFaceShader.MASKED_LIT -> !hasMaskedSkinnedShader
            FilamentFaceShader.BLEND_LIT -> !hasBlendSkinnedShader && !hasUnlitSkinnedShader
            FilamentFaceShader.UNLIT_OPAQUE, FilamentFaceShader.UNLIT_MASK, FilamentFaceShader.UNLIT_BLEND -> !hasUnlitSkinnedShader
            FilamentFaceShader.OPAQUE_LIT -> false
        }
    }

    /**
     * Resolved Filament entity render priority and water-reflection caster layer mask derived
     * from an entity's per-face shader paths.
     */
    data class EntityBlendRenderState(
        val hasBlend: Boolean,
        val allBlend: Boolean,
        val priority: Int,
        /** Water reflection layer-mask values, or `null` when mirror layer ownership must be preserved. */
        val waterLayerMaskValues: Int?,
    )

    const val SHADER_PATH_PRIM_BLEND = "prim_blend"
    const val SHADER_PATH_PRIM_LIT_BLEND = "prim_lit_blend"
    const val SHADER_PATH_PRIM_BLEND_2PASS = "prim_blend_2pass"
    const val SHADER_PATH_PRIM_LIT_BLEND_2PASS = "prim_lit_blend_2pass"
    const val SHADER_PATH_PRIM_BLEND_HIGHLIGHT = "prim_blend_highlight"

    /**
     * Whether lit translucent blending (`prim_lit_blend` / `prim_lit_blend_2pass`) is permitted
     * under the current power, frame-budget, device-tier, and material-readiness state. Falls
     * back to unlit `prim_blend` when Battery Saver, [AdaptiveFrameGovernor.BudgetTier.CONSERVE],
     * a constrained [RenderTierPolicy] (`!tierPolicy.allowLitBlend`), or an unloaded
     * `prim_lit_blend` material (`!primLitBlendReady`) is active.
     */
    fun isLitBlendAllowed(
        batterySaverActive: Boolean,
        budgetTier: AdaptiveFrameGovernor.BudgetTier,
        tierPolicy: RenderTierPolicy = RenderTierPolicy.STANDARD,
        primLitBlendReady: Boolean = true,
    ): Boolean = !batterySaverActive &&
        budgetTier != AdaptiveFrameGovernor.BudgetTier.CONSERVE &&
        tierPolicy.allowLitBlend &&
        primLitBlendReady

    /**
     * Whether two-pass double-sided blending (`prim_lit_blend_2pass` / `prim_blend_2pass`) is
     * permitted under the current power, frame-budget, device-tier, thermal-pressure, and
     * material-readiness state. Falls back to single-pass blend materials when Battery Saver,
     * [AdaptiveFrameGovernor.BudgetTier.CONSERVE], `!tierPolicy.allowTwoPassBlend`, elevated or
     * throttling [thermalPressure], or a required unloaded two-pass blend material
     * (`!primBlend2PassReady`, or `litBlendAllowed && !primLitBlend2PassReady`) is active.
     */
    fun isTwoPassBlendAllowed(
        batterySaverActive: Boolean,
        budgetTier: AdaptiveFrameGovernor.BudgetTier,
        tierPolicy: RenderTierPolicy = RenderTierPolicy.STANDARD,
        thermalPressure: ThermalPressure = ThermalPressure.NONE,
        primBlend2PassReady: Boolean = true,
        primLitBlend2PassReady: Boolean = true,
        litBlendAllowed: Boolean = true,
    ): Boolean = !batterySaverActive &&
        budgetTier != AdaptiveFrameGovernor.BudgetTier.CONSERVE &&
        tierPolicy.allowTwoPassBlend &&
        thermalPressure == ThermalPressure.NONE &&
        primBlend2PassReady &&
        (!litBlendAllowed || primLitBlend2PassReady)

    /**
     * Whether attaching the optional or tier-deferred material [materialName] via
     * `WorldRenderer.attachOptionalMaterial` must trigger `forceSync = true` so existing
     * scene faces re-evaluate their shader binding on the next sync pass.
     */
    fun shouldForceSyncOnOptionalMaterialAttach(materialName: String): Boolean = when (materialName) {
        RenderTierPolicy.MATERIAL_PRIM_MIRROR,
        RenderTierPolicy.MATERIAL_PRIM_BLEND_2PASS,
        RenderTierPolicy.MATERIAL_PRIM_LIT_BLEND,
        RenderTierPolicy.MATERIAL_PRIM_LIT_BLEND_2PASS,
        -> true

        else -> false
    }

    /**
     * Whether [path] is a Filament alpha-blended shader path, including two-pass double-sided
     * variants (`prim_blend_2pass`, `prim_lit_blend_2pass`) and the unlit Highlight Transparent
     * diagnostic shader (`prim_blend_highlight`).
     */
    fun isBlendShaderPath(path: String): Boolean = path == SHADER_PATH_PRIM_BLEND ||
        path == SHADER_PATH_PRIM_LIT_BLEND ||
        path == SHADER_PATH_PRIM_BLEND_2PASS ||
        path == SHADER_PATH_PRIM_LIT_BLEND_2PASS ||
        path == SHADER_PATH_PRIM_BLEND_HIGHLIGHT

    /**
     * Partitioning plan for a multi-face Filament renderable.
     *
     * - All-opaque/masked objects keep a single primary entity at [FilamentRenderPolicy.PRIORITY_OPAQUE_WORLD]
     *   with [WaterRenderLayers.CASTER_LAYER_VALUES].
     * - All-blend objects keep a single primary entity at [FilamentRenderPolicy.PRIORITY_TRANSPARENT_AND_PARTICLES]
     *   with [WaterRenderLayers.NON_CASTER_LAYER_VALUES].
     * - Mixed-face world objects split into an opaque/masked primary entity at
     *   [FilamentRenderPolicy.PRIORITY_OPAQUE_WORLD] (`CASTER_LAYER_VALUES`) and a companion
     *   blended entity at [FilamentRenderPolicy.PRIORITY_TRANSPARENT_AND_PARTICLES]
     *   (`NON_CASTER_LAYER_VALUES`).
     * - HUD prims are never split and keep `waterLayerMaskValues == null`.
     */
    data class SplitRenderablePlan(
        val primaryFaceIndices: IntArray,
        val blendFaceIndices: IntArray,
        val isMixed: Boolean,
        val primaryPriority: Int,
        val primaryWaterLayerMaskValues: Int?,
        val blendPriority: Int?,
        val blendWaterLayerMaskValues: Int?,
    ) {
        fun matchesPartition(primary: IntArray, blend: IntArray): Boolean = primaryFaceIndices.contentEquals(primary) &&
            blendFaceIndices.contentEquals(blend)

        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is SplitRenderablePlan) return false
            return primaryFaceIndices.contentEquals(other.primaryFaceIndices) &&
                blendFaceIndices.contentEquals(other.blendFaceIndices) &&
                isMixed == other.isMixed &&
                primaryPriority == other.primaryPriority &&
                primaryWaterLayerMaskValues == other.primaryWaterLayerMaskValues &&
                blendPriority == other.blendPriority &&
                blendWaterLayerMaskValues == other.blendWaterLayerMaskValues
        }

        override fun hashCode(): Int {
            var result = primaryFaceIndices.contentHashCode()
            result = 31 * result + blendFaceIndices.contentHashCode()
            result = 31 * result + isMixed.hashCode()
            result = 31 * result + primaryPriority
            result = 31 * result + (primaryWaterLayerMaskValues ?: 0)
            result = 31 * result + (blendPriority ?: 0)
            result = 31 * result + (blendWaterLayerMaskValues ?: 0)
            return result
        }
    }

    /**
     * Resolve how an entity's faces should be partitioned across its primary renderable and
     * optional companion blended renderable.
     */
    fun resolveSplitRenderablePlan(
        shaderPaths: Array<String>,
        isMirror: Boolean = false,
        hud: Boolean = false,
    ): SplitRenderablePlan {
        if (hud) {
            return SplitRenderablePlan(
                primaryFaceIndices = IntArray(shaderPaths.size) { it },
                blendFaceIndices = IntArray(0),
                isMixed = false,
                primaryPriority = FilamentRenderPolicy.PRIORITY_OPAQUE_WORLD,
                primaryWaterLayerMaskValues = null,
                blendPriority = null,
                blendWaterLayerMaskValues = null,
            )
        }
        var blendCount = 0
        for (path in shaderPaths) {
            if (isBlendShaderPath(path)) blendCount++
        }
        val opaqueCount = shaderPaths.size - blendCount
        return when {
            opaqueCount > 0 && blendCount > 0 -> {
                val opaqueIndices = IntArray(opaqueCount)
                val blendIndices = IntArray(blendCount)
                var oIdx = 0
                var bIdx = 0
                for (i in shaderPaths.indices) {
                    if (isBlendShaderPath(shaderPaths[i])) {
                        blendIndices[bIdx++] = i
                    } else {
                        opaqueIndices[oIdx++] = i
                    }
                }
                SplitRenderablePlan(
                    primaryFaceIndices = opaqueIndices,
                    blendFaceIndices = blendIndices,
                    isMixed = true,
                    primaryPriority = FilamentRenderPolicy.PRIORITY_OPAQUE_WORLD,
                    primaryWaterLayerMaskValues = if (isMirror) null else WaterRenderLayers.CASTER_LAYER_VALUES,
                    blendPriority = FilamentRenderPolicy.PRIORITY_TRANSPARENT_AND_PARTICLES,
                    blendWaterLayerMaskValues = WaterRenderLayers.NON_CASTER_LAYER_VALUES,
                )
            }

            blendCount > 0 -> SplitRenderablePlan(
                primaryFaceIndices = IntArray(shaderPaths.size) { it },
                blendFaceIndices = IntArray(0),
                isMixed = false,
                primaryPriority = FilamentRenderPolicy.PRIORITY_TRANSPARENT_AND_PARTICLES,
                primaryWaterLayerMaskValues = if (isMirror) null else WaterRenderLayers.NON_CASTER_LAYER_VALUES,
                blendPriority = null,
                blendWaterLayerMaskValues = null,
            )

            else -> SplitRenderablePlan(
                primaryFaceIndices = IntArray(shaderPaths.size) { it },
                blendFaceIndices = IntArray(0),
                isMixed = false,
                primaryPriority = FilamentRenderPolicy.PRIORITY_OPAQUE_WORLD,
                primaryWaterLayerMaskValues = if (isMirror) null else WaterRenderLayers.CASTER_LAYER_VALUES,
                blendPriority = null,
                blendWaterLayerMaskValues = null,
            )
        }
    }

    /**
     * Pure-Kotlin lifecycle synchronizer shared by `WorldRenderer`, `AvatarRenderer`, and JVM
     * lifecycle tests so primary and companion blended entities stay in lockstep across
     * repartitioning, transforms, visibility, GPU skinning, shadow flags, AABBs, and teardown.
     */
    object SplitRenderableLifecycle {
        data class SyncResult(
            val blendEntity: Int,
            val primaryFaceIndices: IntArray,
            val blendFaceIndices: IntArray,
            val rebuilt: Boolean,
        )

        /**
         * Synchronize primary and companion blended entities for a dynamic `Drawn` object against
         * [plan]. Rebuilds renderable components only when the face partition changes; otherwise
         * updates priority and water-reflection layer masks in place.
         */
        fun syncDrawnSplit(
            primaryEntity: Int,
            currentBlendEntity: Int,
            currentPrimaryFaceIndices: IntArray,
            currentBlendFaceIndices: IntArray,
            plan: SplitRenderablePlan,
            hiddenInScene: Boolean,
            createCompanionEntity: () -> Int,
            destroyCompanionEntity: (Int) -> Unit,
            rebuildRenderable: (entity: Int, faceIndices: IntArray, priority: Int, waterLayerMaskValues: Int?, addToScene: Boolean) -> Unit,
            updatePriorityAndLayer: (entity: Int, priority: Int, waterLayerMaskValues: Int?) -> Unit,
            applyCompanionTransform: (Int) -> Unit,
            syncSkinningBones: (Int) -> Unit,
        ): SyncResult {
            val partitionChanged = !plan.matchesPartition(currentPrimaryFaceIndices, currentBlendFaceIndices) ||
                (plan.isMixed && currentBlendEntity == 0) ||
                (!plan.isMixed && currentBlendEntity != 0)
            if (!partitionChanged) {
                updatePriorityAndLayer(primaryEntity, plan.primaryPriority, plan.primaryWaterLayerMaskValues)
                if (currentBlendEntity != 0 && plan.blendPriority != null) {
                    updatePriorityAndLayer(currentBlendEntity, plan.blendPriority, plan.blendWaterLayerMaskValues)
                }
                return SyncResult(
                    blendEntity = currentBlendEntity,
                    primaryFaceIndices = currentPrimaryFaceIndices,
                    blendFaceIndices = currentBlendFaceIndices,
                    rebuilt = false,
                )
            }
            var nextBlendEntity = currentBlendEntity
            if (!plan.isMixed && nextBlendEntity != 0) {
                destroyCompanionEntity(nextBlendEntity)
                nextBlendEntity = 0
            }
            rebuildRenderable(
                primaryEntity,
                plan.primaryFaceIndices,
                plan.primaryPriority,
                plan.primaryWaterLayerMaskValues,
                !hiddenInScene,
            )
            syncSkinningBones(primaryEntity)
            if (plan.isMixed) {
                if (nextBlendEntity == 0) {
                    nextBlendEntity = createCompanionEntity()
                    applyCompanionTransform(nextBlendEntity)
                }
                rebuildRenderable(
                    nextBlendEntity,
                    plan.blendFaceIndices,
                    plan.blendPriority ?: FilamentRenderPolicy.PRIORITY_TRANSPARENT_AND_PARTICLES,
                    plan.blendWaterLayerMaskValues,
                    !hiddenInScene,
                )
                syncSkinningBones(nextBlendEntity)
            }
            return SyncResult(
                blendEntity = nextBlendEntity,
                primaryFaceIndices = plan.primaryFaceIndices,
                blendFaceIndices = plan.blendFaceIndices,
                rebuilt = true,
            )
        }

        /**
         * Resolve whether a split renderable entity should cast shadows.
         *
         * Companion blended entities (`isCompanionBlendEntity = true`) never cast shadows because
         * blended prim materials omit `transparentShadow : true` and would otherwise cast solid
         * opaque shadows. Primary entities inherit [objectCastShadows] unless all applied PBR
         * faces have streamed in as [AlphaMode.BLEND].
         */
        fun resolveEntityCastShadows(
            isCompanionBlendEntity: Boolean,
            objectCastShadows: Boolean,
            allFacesPbrBlend: Boolean = false,
        ): Boolean = !isCompanionBlendEntity && objectCastShadows && !allFacesPbrBlend

        fun forEachEntity(primaryEntity: Int, blendEntity: Int, action: (Int) -> Unit) {
            if (primaryEntity != 0) action(primaryEntity)
            if (blendEntity != 0) action(blendEntity)
        }

        fun destroyEntities(
            primaryEntity: Int,
            blendEntity: Int,
            destroyEntity: (Int) -> Unit,
        ) {
            if (blendEntity != 0) destroyEntity(blendEntity)
            if (primaryEntity != 0) destroyEntity(primaryEntity)
        }
    }

    /**
     * Whether a Battery Saver / budget-tier / device-tier / thermal-pressure `allowLitBlend` or
     * `allowTwoPassBlend` transition should trigger a material rebind for a face currently bound
     * with [appliedShaderPath]. Faces already using the unlit `"prim_blend_highlight"` path do not
     * depend on `allowLitBlend` or `allowTwoPassBlend`.
     */
    fun shouldRebindForBlendTierChange(
        appliedLitBlendAllowed: Boolean,
        allowLitBlend: Boolean,
        appliedShaderPath: String,
        appliedTwoPassBlendAllowed: Boolean = true,
        allowTwoPassBlend: Boolean = appliedTwoPassBlendAllowed,
    ): Boolean = (appliedLitBlendAllowed != allowLitBlend || appliedTwoPassBlendAllowed != allowTwoPassBlend) &&
        appliedShaderPath != SHADER_PATH_PRIM_BLEND_HIGHLIGHT &&
        isBlendShaderPath(appliedShaderPath)

    /**
     * Compute Filament entity render priority and water reflection caster layer-mask values from
     * the entity's applied per-face shader paths. Mirror reflection probes keep their dedicated
     * mirror layer ownership (`waterLayerMaskValues == null`).
     */
    fun resolveEntityBlendRenderState(
        shaderPaths: Array<String>,
        isMirror: Boolean = false,
    ): EntityBlendRenderState {
        var hasBlend = false
        var allBlend = shaderPaths.isNotEmpty()
        for (path in shaderPaths) {
            if (isBlendShaderPath(path)) {
                hasBlend = true
            } else {
                allBlend = false
            }
        }
        val priority = if (hasBlend) {
            FilamentRenderPolicy.PRIORITY_TRANSPARENT_AND_PARTICLES
        } else {
            FilamentRenderPolicy.PRIORITY_OPAQUE_WORLD
        }
        val waterLayerMaskValues = when {
            isMirror -> null
            allBlend -> WaterRenderLayers.NON_CASTER_LAYER_VALUES
            else -> WaterRenderLayers.CASTER_LAYER_VALUES
        }
        return EntityBlendRenderState(
            hasBlend = hasBlend,
            allBlend = allBlend,
            priority = priority,
            waterLayerMaskValues = waterLayerMaskValues,
        )
    }

    /**
     * Unified pure-Kotlin highlight predicate for Filament's Highlight Transparent debug pass.
     *
     * Used by both the cache check and bind step in [WorldRenderer.refreshTextures] so both sides
     * resolve blend and hidden eligibility identically through [AlphaResolver.resolve] and
     * [selectFilamentFaceShader] without per-frame material churn.
     */
    fun shouldHighlightTransparentFace(
        highlightTransparent: Boolean,
        hud: Boolean = false,
        isMirror: Boolean = false,
        isInvisibleTexture: Boolean = false,
        faceAlpha: Float = 1f,
        isBom: Boolean = false,
        textureHasAlpha: Boolean = false,
        textureFullyTransparent: Boolean = false,
        pbrAlphaMode: AlphaMode? = null,
        pbrAlphaCutoff: Float = 0.5f,
        legacyAlphaMode: LegacyAlphaMode? = null,
        legacyAlphaCutoff: Float = 0f,
        fullbright: Boolean = false,
        glow: Float = 0f,
        allowLitBlend: Boolean = true,
    ): Boolean {
        if (!highlightTransparent || hud || isMirror) return false
        if (faceAlpha < 0.99f) return true
        val resolvedAlpha = AlphaResolver.resolve(
            hud = false,
            isInvisibleTexture = isInvisibleTexture,
            faceAlpha = faceAlpha,
            isBom = isBom,
            textureHasAlpha = textureHasAlpha,
            textureFullyTransparent = textureFullyTransparent,
            pbrAlphaMode = pbrAlphaMode,
            pbrAlphaCutoff = pbrAlphaCutoff,
            legacyAlphaMode = legacyAlphaMode,
            legacyAlphaCutoff = legacyAlphaCutoff,
        )
        return when (
            selectFilamentFaceShader(
                resolvedAlpha = resolvedAlpha,
                fullbright = fullbright,
                glow = glow,
                hud = false,
                allowLitBlend = allowLitBlend,
            )
        ) {
            FilamentFaceShader.HIDDEN,
            FilamentFaceShader.BLEND_LIT,
            FilamentFaceShader.UNLIT_BLEND,
            -> true

            FilamentFaceShader.OPAQUE_LIT,
            FilamentFaceShader.MASKED_LIT,
            FilamentFaceShader.UNLIT_OPAQUE,
            FilamentFaceShader.UNLIT_MASK,
            -> false
        }
    }

    /**
     * Whether a non-HUD prim or attachment face should be completely hidden (discarded via
     * masked `INVISIBLE_APPEARANCE`) rather than drawn opaque or alpha-blended. Delegates to
     * [AlphaResolver.shouldHideTransparentFace].
     */
    fun shouldHideTransparentFace(
        hud: Boolean,
        isInvisibleTexture: Boolean,
        alpha: Float,
        isBom: Boolean,
        pbrAlphaMode: AlphaMode?,
        textureFullyTransparent: Boolean = false,
        legacyAlphaMode: LegacyAlphaMode? = null,
    ): Boolean = AlphaResolver.shouldHideTransparentFace(
        hud = hud,
        isInvisibleTexture = isInvisibleTexture,
        faceAlpha = alpha,
        isBom = isBom,
        pbrAlphaMode = pbrAlphaMode,
        textureFullyTransparent = textureFullyTransparent,
        legacyAlphaMode = legacyAlphaMode,
    )

    /**
     * Pre-texture-lookup highlight and blend-tier evaluation for a face in
     * `WorldRenderer.refreshTextures`.
     */
    data class EarlyRefreshFaceGuard(
        val wantEarlyHighlight: Boolean,
        val blendTierChanged: Boolean,
    )

    /**
     * Evaluate transparent-highlight eligibility and lit-blend tier changes before texture lookup
     * in `WorldRenderer.refreshTextures`.
     *
     * - [EarlyRefreshFaceGuard.wantEarlyHighlight] is `true` when [highlightTransparent] is enabled
     *   and the face is statically hidden, semi-transparent (`faceAlpha < 0.99f`), currently using
     *   a blend shader path (including `"prim_blend_highlight"`), or already highlighted.
     * - [EarlyRefreshFaceGuard.blendTierChanged] delegates to [shouldRebindForBlendTierChange] so
     *   `"prim_blend"` and `"prim_lit_blend"` rebind on `allowLitBlend` transitions while
     *   `"prim_blend_highlight"` and non-blend paths do not.
     */
    fun evaluateEarlyRefreshFaceGuard(
        highlightTransparent: Boolean,
        staticHidden: Boolean,
        faceAlpha: Float,
        appliedShaderPath: String,
        appliedHighlightTransparent: Boolean,
        appliedLitBlendAllowed: Boolean,
        allowLitBlend: Boolean,
        appliedTwoPassBlendAllowed: Boolean = true,
        allowTwoPassBlend: Boolean = appliedTwoPassBlendAllowed,
    ): EarlyRefreshFaceGuard {
        val wantEarlyHighlight = highlightTransparent && (
            staticHidden ||
                faceAlpha < 0.99f ||
                isBlendShaderPath(appliedShaderPath) ||
                appliedHighlightTransparent
            )
        val blendTierChanged = shouldRebindForBlendTierChange(
            appliedLitBlendAllowed = appliedLitBlendAllowed,
            allowLitBlend = allowLitBlend,
            appliedShaderPath = appliedShaderPath,
            appliedTwoPassBlendAllowed = appliedTwoPassBlendAllowed,
            allowTwoPassBlend = allowTwoPassBlend,
        )
        return EarlyRefreshFaceGuard(
            wantEarlyHighlight = wantEarlyHighlight,
            blendTierChanged = blendTierChanged,
        )
    }

    /**
     * Effective shadow detail after the software-OpenGL-ES shadow gate
     * (Publish #649): shadow mapping (CSM cascades, spot shadow maps, and
     * screen-space contact shadows) is hard-off where [shadowsSupported] is
     * false, whatever detail the user picked; supported renderers keep the
     * picked detail verbatim.
     */
    fun resolveEffectiveShadowDetail(
        shadowDetail: Int,
        shadowsSupported: Boolean,
    ): Int = if (shadowsSupported) shadowDetail else 0

    /**
     * Whether a rigged mesh is safe to draw with the opaque GPU-skinned shader.
     * [gpuSkinningSupported] is false on software OpenGL ES renderers, where
     * Filament's skinning variant exceeds the vertex uniform budget and aborts
     * the process (Publish #648); those meshes take the CPU skinning path.
     */
    fun canUseOpaqueGpuSkinning(
        gpuSkinningEnabled: Boolean,
        materialReady: Boolean,
        cpuSkinRequired: Boolean,
        boneCount: Int,
        allFacesRigged: Boolean,
        anyFaceRequiresCpu: Boolean,
        gpuSkinningSupported: Boolean = true,
    ): Boolean = gpuSkinningEnabled &&
        gpuSkinningSupported &&
        materialReady &&
        !cpuSkinRequired &&
        boneCount in 1..255 &&
        allFacesRigged &&
        !anyFaceRequiresCpu

    /**
     * Gate per-emitter particle stepping and rendering against live [RenderDebugFilter]
     * toggles, Mouselook self-attachment hide, JellyDoll suppression, and 3D distance bounds.
     */
    fun shouldEmitParticles(
        localId: Long,
        filter: RenderDebugFilter,
        isAttachment: Boolean,
        isSelfAttachment: Boolean,
        isMesh: Boolean,
        isSculpt: Boolean,
        isPrim: Boolean,
        isMouselook: Boolean,
        ownerJellyDolled: Boolean,
        distSq: Float,
        maxDistanceMeters: Float,
        attachmentPoint: Int = 0,
    ): Boolean {
        val isolated = filter.isolatedLocalId
        if (isolated != null) return localId == isolated
        if (!filter.showParticles) return false
        if (ownerJellyDolled) return false
        if (distSq > maxDistanceMeters * maxDistanceMeters) return false
        return filter.shouldDrawObject(
            localId = localId,
            isAvatar = false,
            isSelfAvatar = false,
            isAttachment = isAttachment,
            isSelfAttachment = isSelfAttachment,
            isMesh = isMesh,
            isSculpt = isSculpt,
            isPrim = isPrim,
            isMouselook = isMouselook,
            attachmentPoint = attachmentPoint,
        )
    }
}
