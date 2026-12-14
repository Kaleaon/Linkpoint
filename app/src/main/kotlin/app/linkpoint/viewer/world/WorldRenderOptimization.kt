package app.linkpoint.viewer.world

import app.linkpoint.core.DeviceTier
import app.linkpoint.core.diagnostics.RenderDebugFilter
import app.linkpoint.core.scene.AlphaMode
import app.linkpoint.core.scene.AlphaResolver
import app.linkpoint.core.scene.LegacyAlphaMode
import app.linkpoint.core.scene.PCode
import app.linkpoint.core.scene.ResolvedAlphaKind
import app.linkpoint.core.scene.ResolvedFaceAlpha
import app.linkpoint.core.scene.SimObject
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs

/**
 * Anti-aliasing mode for Filament's 3D viewport (`View.antiAliasing`,
 * `View.temporalAntiAliasingOptions`, and `View.multiSampleAntiAliasingOptions`).
 */
enum class AntiAliasingMode(
    val key: String,
    val label: String,
    val shortLabel: String,
) {
    NONE(key = "none", label = "Off", shortLabel = "Off"),
    FXAA(key = "fxaa", label = "FXAA", shortLabel = "FXAA"),
    TAA(key = "taa", label = "TAA", shortLabel = "TAA"),
    MSAA_4X(key = "msaa_4x", label = "MSAA 4x", shortLabel = "MSAA 4x"),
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
) {
    OFF(key = "off", label = "Off", shortLabel = "Off"),
    LOW(key = "low", label = "Low", shortLabel = "Low"),
    MEDIUM(key = "medium", label = "Medium", shortLabel = "Med"),
    HIGH(key = "high", label = "High", shortLabel = "High"),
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
    val maxAvatarComplexity: Int,
    val antiAliasingMode: AntiAliasingMode,
    val ssaoQuality: SsaoQuality,
    val ssrEnabled: Boolean,
) {
    LOW(
        level = 0,
        key = "low",
        label = "Low",
        shortLabel = "Low",
        summary = "64m draw · 500 objects · 0.75x LOD · no shadows · max battery",
        drawDistanceMeters = 64f,
        maxDrawnObjects = 500,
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
        vramBudgetMb = 128,
        maxAvatarComplexity = 50_000,
        antiAliasingMode = AntiAliasingMode.FXAA,
        ssaoQuality = SsaoQuality.OFF,
        ssrEnabled = false,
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
        maxAvatarComplexity = 80_000,
        antiAliasingMode = AntiAliasingMode.FXAA,
        ssaoQuality = SsaoQuality.LOW,
        ssrEnabled = false,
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
        maxAvatarComplexity = 120_000,
        antiAliasingMode = AntiAliasingMode.FXAA,
        ssaoQuality = SsaoQuality.MEDIUM,
        ssrEnabled = false,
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
        maxAvatarComplexity = 160_000,
        antiAliasingMode = AntiAliasingMode.FXAA,
        ssaoQuality = SsaoQuality.MEDIUM,
        ssrEnabled = false,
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
        maxAvatarComplexity = 200_000,
        antiAliasingMode = AntiAliasingMode.TAA,
        ssaoQuality = SsaoQuality.HIGH,
        ssrEnabled = true,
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
        maxAvatarComplexity = 260_000,
        antiAliasingMode = AntiAliasingMode.TAA,
        ssaoQuality = SsaoQuality.HIGH,
        ssrEnabled = true,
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
        maxAvatarComplexity = 350_000,
        antiAliasingMode = AntiAliasingMode.TAA,
        ssaoQuality = SsaoQuality.HIGH,
        ssrEnabled = true,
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
        maxAvatarComplexity = maxAvatarComplexity,
        antiAliasingMode = antiAliasingMode,
        ssaoQuality = ssaoQuality,
        ssrEnabled = ssrEnabled,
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
        ssrEnabled == other.ssrEnabled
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

    fun sanitizeName(raw: String): String = raw.trim().replace(Regex("\\s+"), " ").take(MAX_PRESET_NAME_LENGTH)

    fun encode(presets: List<SavedGraphicsPreset>): String {
        val arr = JSONArray()
        for (preset in presets.take(MAX_SAVED_PRESETS)) {
            val s = preset.snapshot.clamped()
            val obj = JSONObject()
                .put("name", sanitizeName(preset.name))
                .put("draw", s.drawDistanceMeters.toDouble())
                .put("objs", s.maxDrawnObjects)
                .put("lod", s.lodFactor.toDouble())
                .put("dynRes", s.dynamicResolutionEnabled)
                .put("shadows", s.shadowDetail)
                .put("shadowScale", s.shadowResolutionScale.toDouble())
                .put("glow", s.glowOn)
                .put("bounce", s.bounceLightLevel)
                .put("adaptExp", s.adaptiveExposure)
                .put("skyIbl", s.dynamicSkyIbl)
                .put("gpuSkin", s.gpuSkinningEnabled)
                .put("vram", s.vramBudgetMb)
                .put("arc", s.maxAvatarComplexity)
                .put("aa", s.antiAliasingMode.key)
                .put("ssao", s.ssaoQuality.key)
                .put("ssr", s.ssrEnabled)
            arr.put(obj)
        }
        return arr.toString()
    }

    fun decode(raw: String?): List<SavedGraphicsPreset> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            val out = ArrayList<SavedGraphicsPreset>(arr.length())
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val name = sanitizeName(obj.optString("name", ""))
                if (name.isEmpty()) continue
                val snap = GraphicsQualitySnapshot(
                    drawDistanceMeters = obj.optDouble("draw", WorldRenderOptimization.DEFAULT_DRAW_DISTANCE_METERS.toDouble()).toFloat(),
                    maxDrawnObjects = obj.optInt("objs", WorldRenderOptimization.DEFAULT_DRAWN_OBJECTS),
                    lodFactor = obj.optDouble("lod", WorldRenderOptimization.DEFAULT_LOD_FACTOR.toDouble()).toFloat(),
                    dynamicResolutionEnabled = obj.optBoolean("dynRes", true),
                    shadowDetail = obj.optInt("shadows", 1),
                    shadowResolutionScale = obj.optDouble("shadowScale", 1.0).toFloat(),
                    glowOn = obj.optBoolean("glow", true),
                    bounceLightLevel = obj.optInt("bounce", 0),
                    adaptiveExposure = obj.optBoolean("adaptExp", false),
                    dynamicSkyIbl = obj.optBoolean("skyIbl", true),
                    gpuSkinningEnabled = obj.optBoolean("gpuSkin", true),
                    vramBudgetMb = obj.optInt("vram", 256),
                    maxAvatarComplexity = obj.optInt("arc", 120_000),
                    antiAliasingMode = AntiAliasingMode.byKey(obj.optString("aa", AntiAliasingMode.DEFAULT.key)),
                    ssaoQuality = SsaoQuality.byKey(obj.optString("ssao", SsaoQuality.DEFAULT.key)),
                    ssrEnabled = obj.optBoolean("ssr", false),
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
     * Resolve Filament `ColorGrading.Builder` LUT precision and Display P3 wide-color-gamut output.
     *
     * - Falls back to [ColorGradingLutQuality.MEDIUM] and [DisplayOutputColorSpace.SRGB] whenever
     *   in-app Battery Saver, OS Power Save mode, or thermal throttling / headroom pressure is active.
     * - Otherwise upgrades LUT precision to [ColorGradingLutQuality.ULTRA] when Phototools grading
     *   is active or [ColorGradingLutQuality.HIGH] for normal EEP/world rendering, and enables
     *   [DisplayOutputColorSpace.DISPLAY_P3] when the display reports `Display.isWideColorGamut`.
     */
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
        val outputColorSpace = if (displayWideColorGamut) {
            DisplayOutputColorSpace.DISPLAY_P3
        } else {
            DisplayOutputColorSpace.SRGB
        }
        return ColorGradingOutputProfile(
            lutQuality = lutQuality,
            outputColorSpace = outputColorSpace,
            wideColorGamutEnabled = displayWideColorGamut,
            temporalDitheringEnabled = true,
        )
    }

    const val MIN_DRAW_DISTANCE_METERS = 32f
    const val MAX_DRAW_DISTANCE_METERS = 512f
    const val DEFAULT_DRAW_DISTANCE_METERS = 128f
    const val MIN_EFFECTIVE_DRAW_DISTANCE_FLOOR_METERS = 64f

    const val MIN_DRAWN_OBJECTS = 300
    const val MAX_DRAWN_OBJECTS = 2500
    const val DEFAULT_DRAWN_OBJECTS = 1000

    const val MIN_LOD_FACTOR = 0.5f
    const val MAX_LOD_FACTOR = 4.0f
    const val DEFAULT_LOD_FACTOR = 1.25f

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
    const val STREAMING_SYNC_INTERVAL_NS = 120_000_000L
    const val IDLE_SYNC_INTERVAL_NS = 500_000_000L
    const val PRIORITY_AVATAR_RANGE_METERS = 32f

    /** Resolved Filament dynamic-resolution scaling profile for the active graphics + power mode. */
    data class RenderResolutionProfile(
        val enabled: Boolean,
        val minScale: Float,
        val maxScale: Float,
        val highQualityUpscaling: Boolean,
        val capOptionalPostFx: Boolean = false,
    )

    /**
     * Resolved Filament 1.81.1 anti-aliasing, SSAO, and Screen-Space Reflections profile for
     * [WorldRenderer.syncQualityPostOptions], gated by Battery Saver, thermal throttling,
     * dynamic sky IBL, and post-processing state.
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
    )

    /**
     * Resolve safe Filament 1.81.1 AA, SSAO, and SSR options for the active graphics settings and
     * power/thermal envelope.
     *
     * - Automatically disables SSAO, TAA, MSAA, and SSR when [batterySaverEnabled] or
     *   [thermalThrottling] is active to protect mobile frame pacing.
     * - Enables SSR only when [dynamicSkyIbl] is also active so reflection rays have an IBL fallback.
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
    ): QualityPostOptionsProfile {
        val throttled = batterySaverEnabled || thermalThrottling
        val effectiveSsao = if (throttled) SsaoQuality.OFF else ssaoQuality
        val effectiveSsr = !throttled && ssrEnabled && dynamicSkyIbl

        val wantTaa = !throttled && antiAliasingMode == AntiAliasingMode.TAA
        val requiresPost = wantTaa || effectiveSsr

        val taaEnabled = wantTaa && postProcessingActive
        val fxaaEnabled = when {
            antiAliasingMode == AntiAliasingMode.FXAA -> true
            else -> false
        }
        val msaaSampleCount = when {
            throttled -> 1
            antiAliasingMode == AntiAliasingMode.MSAA_4X -> 4
            wantTaa && !postProcessingActive -> 4
            else -> 1
        }

        val ssaoEnabled = effectiveSsao != SsaoQuality.OFF
        val ssaoResolution = when (effectiveSsao) {
            SsaoQuality.HIGH -> 1.0f
            SsaoQuality.OFF, SsaoQuality.LOW, SsaoQuality.MEDIUM -> 0.5f
        }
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
            ssrEnabled = effectiveSsr,
            ssrThickness = 0.10f,
            ssrBias = 0.01f,
            ssrMaxDistance = 3.0f,
            ssrStride = 2.0f,
            requiresPostProcessing = requiresPost,
        )
    }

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

    fun clampLodFactor(factor: Float): Float = factor.coerceIn(MIN_LOD_FACTOR, MAX_LOD_FACTOR)

    /**
     * Decide whether an object should cast shadows into the sun/projector shadow maps.
     *
     * Skips shadow casting for:
     * - HUD prims (no lights in the HUD scene)
     * - Distant objects beyond the practical CSM shadow horizon
     * - Tiny props (`radius < 0.28m`) beyond 28m that contribute sub-texel shadow noise
     * - Fully transparent / glass prims where all textured faces have alpha < 0.35
     */
    fun shouldCastShadows(
        obj: SimObject,
        hud: Boolean,
        distanceMeters: Float,
        boundingRadiusMeters: Float,
        drawDistanceMeters: Float,
    ): Boolean {
        if (hud) return false
        if (obj.isAvatar) return distanceMeters <= SHADOW_MAX_CASTER_DISTANCE
        val maxShadowDist = minOf(drawDistanceMeters * 0.65f, SHADOW_MAX_CASTER_DISTANCE)
        if (distanceMeters > maxShadowDist) return false
        if (boundingRadiusMeters < SHADOW_TINY_OBJECT_RADIUS && distanceMeters > SHADOW_TINY_OBJECT_MAX_DISTANCE) {
            return false
        }
        val te = obj.textures
        if (te != null && obj.pcode == PCode.PRIM) {
            val defaultAlpha = te.default.color.getOrElse(3) { 1f }
            val explicit = te.explicitFaces
            val hasShadowingFace = if (explicit.isEmpty()) {
                defaultAlpha >= SHADOW_MIN_OPAQUE_ALPHA
            } else {
                defaultAlpha >= SHADOW_MIN_OPAQUE_ALPHA || explicit.any { idx ->
                    te.face(idx).color.getOrElse(3) { 1f } >= SHADOW_MIN_OPAQUE_ALPHA
                }
            }
            if (!hasShadowingFace) return false
        }
        return true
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
    ): RenderResolutionProfile {
        val clampedGovMax = governorMaxScale.coerceIn(0.50f, 1.0f)
        val baseMin = dynamicResolutionMinScale(drawDistanceMeters, maxDrawnObjects)
        return when {
            pictureInPictureMode -> RenderResolutionProfile(
                enabled = true,
                minScale = PIP_MIN_RES_SCALE,
                maxScale = PIP_MAX_RES_SCALE,
                highQualityUpscaling = false,
                capOptionalPostFx = true,
            )

            batterySaverEnabled || thermalTier == ThermalHeadroomTier.THROTTLED -> {
                val effectiveMax = minOf(THERMAL_PROTECT_MAX_RES_SCALE, clampedGovMax)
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
                val effectiveMax = minOf(THERMAL_PRE_THROTTLE_MAX_RES_SCALE, clampedGovMax)
                val effectiveMin = minOf(
                    baseMin,
                    governorMinScale?.coerceIn(0.50f, effectiveMax) ?: baseMin,
                ).coerceAtMost(effectiveMax)
                RenderResolutionProfile(
                    enabled = true,
                    minScale = effectiveMin,
                    maxScale = effectiveMax,
                    highQualityUpscaling = effectiveMax > THERMAL_PROTECT_MAX_RES_SCALE,
                    capOptionalPostFx = true,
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
            preset.ssrEnabled == snapshot.ssrEnabled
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
                    (if (p.ssrEnabled == snapshot.ssrEnabled) 0f else 0.6f)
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
        UNLIT_BLEND,
    }

    /**
     * Map [resolvedAlpha] plus [fullbright], [glow], [hud], and [allowLitBlend] to the exact
     * Filament shader path.
     *
     * Static and GPU-skinned faces share the same canonical core materials (`prim_lit`,
     * `prim_lit_mask`, `prim_lit_blend`, `prim`, `prim_blend`) because Filament compiles GPU
     * skinning variants into every `vertexDomain : object` material automatically.
     *
     * - HUD faces always use the unlit HUD path (`prim` or `prim_blend`).
     * - `HIDDEN` faces use masked discard (`prim_lit_mask`).
     * - `OPAQUE` faces use `prim_lit` unless `fullbright` forces unlit opaque (`prim`).
     * - `MASK` faces use `prim_lit_mask` (including glowing masks via `uGlow` emissive additive)
     *   unless `fullbright` routes them to the unlit blend shader (`prim_blend`).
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
    ): FilamentFaceShader {
        if (hud) {
            return if (resolvedAlpha.isBlended) FilamentFaceShader.UNLIT_BLEND else FilamentFaceShader.UNLIT_OPAQUE
        }
        return when (resolvedAlpha.kind) {
            ResolvedAlphaKind.HIDDEN -> FilamentFaceShader.HIDDEN

            ResolvedAlphaKind.OPAQUE ->
                if (fullbright) FilamentFaceShader.UNLIT_OPAQUE else FilamentFaceShader.OPAQUE_LIT

            ResolvedAlphaKind.MASK ->
                if (fullbright) FilamentFaceShader.UNLIT_BLEND else FilamentFaceShader.MASKED_LIT

            ResolvedAlphaKind.BLEND ->
                if (!fullbright && allowLitBlend) FilamentFaceShader.BLEND_LIT else FilamentFaceShader.UNLIT_BLEND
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
            FilamentFaceShader.UNLIT_OPAQUE, FilamentFaceShader.UNLIT_BLEND -> !hasUnlitSkinnedShader
            FilamentFaceShader.OPAQUE_LIT -> false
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

    /** Whether a rigged mesh is safe to draw with the opaque GPU-skinned shader. */
    fun canUseOpaqueGpuSkinning(
        gpuSkinningEnabled: Boolean,
        materialReady: Boolean,
        cpuSkinRequired: Boolean,
        boneCount: Int,
        allFacesRigged: Boolean,
        anyFaceRequiresCpu: Boolean,
    ): Boolean = gpuSkinningEnabled &&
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
        )
    }
}
