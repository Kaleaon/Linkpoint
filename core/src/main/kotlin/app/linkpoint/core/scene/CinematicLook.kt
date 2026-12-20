package app.linkpoint.core.scene

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import kotlin.math.abs

/** One-click Aurora/Black-Dragon-inspired photography look filters. */
enum class PhotoLookFilter(
    val label: String,
    val exposureOffsetEv: Float,
    val contrastMult: Float,
    val saturationMult: Float,
    val temperatureOffset: Float,
) {
    NEUTRAL("Neutral", 0f, 1.0f, 1.0f, 0f),
    GOLDEN_FILM("Golden Film", 0.12f, 1.08f, 1.14f, 0.26f),
    NOIR("Noir B&W", 0.05f, 1.32f, 0.04f, -0.05f),
    CYBER_NEON("Cyber Neon", 0.08f, 1.20f, 1.38f, -0.18f),
    PASTEL_DREAM("Pastel Dream", 0.22f, 0.90f, 0.86f, 0.10f),
    ARCTIC_FROST("Arctic Frost", 0.06f, 1.06f, 0.88f, -0.34f),
}

/** Filament ColorGrading tone-mapping curve selector. */
enum class ToneMapperCurve(val label: String) {
    NEUTRAL("Neutral"),
    ACES("ACES"),
    FILMIC("Filmic"),
    AGX("AgX"),
    AGX_PUNCHY("AgX Punchy"),
    AGX_GOLDEN("AgX Golden"),
    PBR_NEUTRAL("PBR Neutral"),
    LINEAR("Linear"),
}

/** Aurora-inspired studio portrait backdrop colors for clean subject isolation photography. */
enum class StudioBackdropMode(
    val label: String,
    val overridesWorldSky: Boolean,
    val clearR: Float,
    val clearG: Float,
    val clearB: Float,
) {
    WORLD("World Sky", false, 0f, 0f, 0f),
    STUDIO_BLACK("Studio Black", true, 0.02f, 0.02f, 0.03f),
    STUDIO_WHITE("Studio White", true, 0.96f, 0.96f, 0.98f),
    CHROMA_GREEN("Chroma Green", true, 0.02f, 0.78f, 0.14f),
    SOFT_SLATE("Soft Slate", true, 0.14f, 0.17f, 0.22f),
    CAMERA_PASSTHROUGH("Camera Passthrough", true, 0f, 0f, 0f),
    ;

    /** True when this backdrop renders a transparent 3D viewport over a live CameraX feed. */
    val isTransparentPassthrough: Boolean
        get() = this == CAMERA_PASSTHROUGH
}

/** Focus mode for Depth of Field (Bokeh) camera-target tracking and manual override. */
enum class DofFocusMode(val label: String) {
    AUTO("Auto"),
    LOCKED("Locked"),
    MANUAL("Manual"),
}

/** Live Filament post-processing, Depth of Field, 3-way color grading, and studio isolation settings. */
data class CinematicLookSettings(
    val lookFilter: PhotoLookFilter = PhotoLookFilter.NEUTRAL,
    val toneMapper: ToneMapperCurve = ToneMapperCurve.NEUTRAL,
    val exposureEv: Float = 0f,
    val contrast: Float = 1.0f,
    val saturation: Float = 1.0f,
    val temperature: Float = 0f,
    val tint: Float = 0f,
    val shadowsBalance: Float = 0f,
    val midtonesBalance: Float = 0f,
    val highlightsBalance: Float = 0f,
    val dofEnabled: Boolean = false,
    val dofFocusMode: DofFocusMode = DofFocusMode.AUTO,
    val dofFocusDistanceMeters: Float = CinematicLook.DEFAULT_DOF_FOCUS_DISTANCE_METERS,
    val dofApertureFStop: Float = 2.8f,
    val vignetteEnabled: Boolean = false,
    val vignetteMidPoint: Float = 0.5f,
    val vignetteRoundness: Float = 0.5f,
    val vignetteFeather: Float = 0.5f,
    val isolateSelfOnly: Boolean = false,
    val studioBackdrop: StudioBackdropMode = StudioBackdropMode.WORLD,
    val studioLight: StudioLightState = StudioLightState.DEFAULT,
    val bloomAnamorphism: Float = CinematicLook.DEFAULT_BLOOM_ANAMORPHISM,
    val bloomLensFlare: Boolean = false,
) {
    /** Return a copy with all numeric parameters finite and clamped to safe ranges. */
    fun sanitized(): CinematicLookSettings = CinematicLookSettings(
        lookFilter = lookFilter,
        toneMapper = toneMapper,
        exposureEv = exposureEv.finiteOr(0f).coerceIn(-2.0f, 2.0f),
        contrast = contrast.finiteOr(1.0f).coerceIn(0.4f, 2.0f),
        saturation = saturation.finiteOr(1.0f).coerceIn(0f, 2.0f),
        temperature = temperature.finiteOr(0f).coerceIn(-1f, 1f),
        tint = tint.finiteOr(0f).coerceIn(-1f, 1f),
        shadowsBalance = shadowsBalance.finiteOr(0f).coerceIn(-1f, 1f),
        midtonesBalance = midtonesBalance.finiteOr(0f).coerceIn(-1f, 1f),
        highlightsBalance = highlightsBalance.finiteOr(0f).coerceIn(-1f, 1f),
        dofEnabled = dofEnabled,
        dofFocusMode = dofFocusMode,
        dofFocusDistanceMeters = dofFocusDistanceMeters
            .finiteOr(CinematicLook.DEFAULT_DOF_FOCUS_DISTANCE_METERS)
            .coerceIn(CinematicLook.MIN_DOF_FOCUS_DISTANCE_METERS, CinematicLook.MAX_DOF_FOCUS_DISTANCE_METERS),
        dofApertureFStop = dofApertureFStop.finiteOr(2.8f).coerceIn(1.4f, 16f),
        vignetteEnabled = vignetteEnabled,
        vignetteMidPoint = vignetteMidPoint.finiteOr(0.5f).coerceIn(0.0f, 1.0f),
        vignetteRoundness = vignetteRoundness.finiteOr(0.5f).coerceIn(0.0f, 1.0f),
        vignetteFeather = vignetteFeather.finiteOr(0.5f).coerceIn(0.05f, 1.0f),
        isolateSelfOnly = isolateSelfOnly,
        studioBackdrop = studioBackdrop,
        studioLight = studioLight.sanitized(),
        bloomAnamorphism = bloomAnamorphism
            .finiteOr(CinematicLook.DEFAULT_BLOOM_ANAMORPHISM)
            .coerceIn(CinematicLook.MIN_BLOOM_ANAMORPHISM, CinematicLook.MAX_BLOOM_ANAMORPHISM),
        bloomLensFlare = bloomLensFlare,
    )

    companion object {
        val DEFAULT = CinematicLookSettings()

        private fun Float.finiteOr(fallback: Float): Float = if (isFinite()) this else fallback
    }
}

/** User-saved named look preset persisted across app restarts. */
data class SavedLookPreset(
    val id: String,
    val name: String,
    val settings: CinematicLookSettings,
) {
    fun sanitized(): SavedLookPreset {
        val safeName = name.trim().take(MAX_NAME_LENGTH).ifEmpty { "Custom Look" }
        val safeId = id.trim().take(64).ifEmpty { safeName }
        return SavedLookPreset(
            id = safeId,
            name = safeName,
            settings = settings.sanitized(),
        )
    }

    companion object {
        const val MAX_NAME_LENGTH = 48
        const val MAX_SAVED_LOOK_PRESETS = 24
    }
}

/** Resolved clamped parameters ready for Filament `ColorGrading`, `View.DepthOfFieldOptions`, and `View.VignetteOptions`. */
data class ResolvedCinematicGrade(
    val active: Boolean,
    val toneMapper: ToneMapperCurve,
    val exposureEv: Float,
    val contrast: Float,
    val saturation: Float,
    val temperature: Float,
    val tint: Float,
    val shadowsBalance: Float,
    val midtonesBalance: Float,
    val highlightsBalance: Float,
    val dofEnabled: Boolean,
    val dofFocusDistanceMeters: Float,
    val dofCocScale: Float,
    val dofApertureFStop: Float = 2.8f,
    val colorGradingActive: Boolean = active,
    val dofFocusMode: DofFocusMode = DofFocusMode.AUTO,
    val vignetteEnabled: Boolean = false,
    val vignetteMidPoint: Float = 0.5f,
    val vignetteRoundness: Float = 0.5f,
    val vignetteFeather: Float = 0.5f,
    val bloomAnamorphism: Float = CinematicLook.DEFAULT_BLOOM_ANAMORPHISM,
    val bloomLensFlare: Boolean = false,
)

/** Filament `ColorGrading.Builder.shadowsMidtonesHighlights` 4-float parameters. */
data class ThreeWayColorGradeArrays(
    val shadows: FloatArray,
    val midtones: FloatArray,
    val highlights: FloatArray,
    val ranges: FloatArray,
)

/** Pure-Kotlin resolver combining filter presets with manual exposure/contrast/saturation/3-way/DoF sliders. */
object CinematicLook {
    const val MIN_DOF_FOCUS_DISTANCE_METERS: Float = 0.5f
    const val MAX_DOF_FOCUS_DISTANCE_METERS: Float = 120f
    const val DEFAULT_DOF_FOCUS_DISTANCE_METERS: Float = 4.0f
    const val DOF_FOCUS_UPDATE_THRESHOLD_METERS: Float = 0.01f
    const val MIN_BLOOM_ANAMORPHISM: Float = 0.25f
    const val MAX_BLOOM_ANAMORPHISM: Float = 4.0f
    const val DEFAULT_BLOOM_ANAMORPHISM: Float = 1.0f

    fun resolve(settings: CinematicLookSettings): ResolvedCinematicGrade {
        val safe = settings.sanitized()
        val flt = safe.lookFilter
        val exposure = (safe.exposureEv + flt.exposureOffsetEv).coerceIn(-2.5f, 2.5f)
        val contrast = (safe.contrast * flt.contrastMult).coerceIn(0.4f, 2.0f)
        val saturation = (safe.saturation * flt.saturationMult).coerceIn(0f, 2.0f)
        val temperature = (safe.temperature + flt.temperatureOffset).coerceIn(-1f, 1f)
        val tint = safe.tint.coerceIn(-1f, 1f)
        val shadows = safe.shadowsBalance.coerceIn(-1f, 1f)
        val midtones = safe.midtonesBalance.coerceIn(-1f, 1f)
        val highlights = safe.highlightsBalance.coerceIn(-1f, 1f)
        val focusDist = safe.dofFocusDistanceMeters.coerceIn(
            MIN_DOF_FOCUS_DISTANCE_METERS,
            MAX_DOF_FOCUS_DISTANCE_METERS,
        )
        val fStop = safe.dofApertureFStop.coerceIn(1.4f, 16f)
        // Smaller f-stop -> stronger Circle-of-Confusion bokeh scale for Filament's mobile DoF pass.
        val cocScale = (2.8f / fStop).coerceIn(0.18f, 2.2f)

        val colorGradingActive =
            safe.lookFilter != PhotoLookFilter.NEUTRAL ||
                safe.toneMapper != ToneMapperCurve.NEUTRAL ||
                safe.vignetteEnabled ||
                abs(exposure) > 0.02f ||
                abs(contrast - 1f) > 0.02f ||
                abs(saturation - 1f) > 0.02f ||
                abs(temperature) > 0.02f ||
                abs(tint) > 0.02f ||
                abs(shadows) > 0.02f ||
                abs(midtones) > 0.02f ||
                abs(highlights) > 0.02f
        val needsPost = safe.dofEnabled || colorGradingActive

        return ResolvedCinematicGrade(
            active = needsPost,
            toneMapper = safe.toneMapper,
            exposureEv = exposure,
            contrast = contrast,
            saturation = saturation,
            temperature = temperature,
            tint = tint,
            shadowsBalance = shadows,
            midtonesBalance = midtones,
            highlightsBalance = highlights,
            dofEnabled = safe.dofEnabled,
            dofFocusDistanceMeters = focusDist,
            dofCocScale = cocScale,
            dofApertureFStop = fStop,
            colorGradingActive = colorGradingActive,
            dofFocusMode = safe.dofFocusMode,
            vignetteEnabled = safe.vignetteEnabled,
            vignetteMidPoint = safe.vignetteMidPoint,
            vignetteRoundness = safe.vignetteRoundness,
            vignetteFeather = safe.vignetteFeather,
            bloomAnamorphism = safe.bloomAnamorphism,
            bloomLensFlare = safe.bloomLensFlare,
        )
    }

    /**
     * Compute the live camera-to-target focus distance in meters from the active [CameraPose]
     * (tracking entity targets in Free Orbit mode and the orbit pivot in Follow or Camera Pan
     * modes), clamped to `[MIN_DOF_FOCUS_DISTANCE_METERS, MAX_DOF_FOCUS_DISTANCE_METERS]`.
     */
    fun computeAutoFocusDistanceMeters(
        pose: CameraPose,
        fallbackMeters: Float = DEFAULT_DOF_FOCUS_DISTANCE_METERS,
    ): Float {
        val safeFallback = if (fallbackMeters.isFinite()) {
            fallbackMeters.coerceIn(MIN_DOF_FOCUS_DISTANCE_METERS, MAX_DOF_FOCUS_DISTANCE_METERS)
        } else {
            DEFAULT_DOF_FOCUS_DISTANCE_METERS
        }
        val rawDist = (pose.center - pose.eye).length()
        if (!rawDist.isFinite() || rawDist < 1e-4f) {
            return safeFallback
        }
        return rawDist.coerceIn(MIN_DOF_FOCUS_DISTANCE_METERS, MAX_DOF_FOCUS_DISTANCE_METERS)
    }

    /**
     * Resolve the active Depth of Field focal plane distance in meters for the current frame.
     * In [DofFocusMode.AUTO], tracks [cameraTargetDistanceMeters] when available; in
     * [DofFocusMode.LOCKED] and [DofFocusMode.MANUAL], holds [grade.dofFocusDistanceMeters].
     */
    fun resolveLiveDofFocusDistanceMeters(
        grade: ResolvedCinematicGrade,
        cameraTargetDistanceMeters: Float?,
    ): Float {
        val raw = if (grade.dofFocusMode == DofFocusMode.AUTO && cameraTargetDistanceMeters != null && cameraTargetDistanceMeters.isFinite()) {
            cameraTargetDistanceMeters
        } else {
            grade.dofFocusDistanceMeters
        }
        return if (raw.isFinite()) {
            raw.coerceIn(MIN_DOF_FOCUS_DISTANCE_METERS, MAX_DOF_FOCUS_DISTANCE_METERS)
        } else {
            DEFAULT_DOF_FOCUS_DISTANCE_METERS
        }
    }

    /**
     * Return true when the live focus distance should be pushed to the renderer (first update or
     * change exceeds [thresholdMeters]).
     */
    fun shouldUpdateLiveDofFocusDistance(
        appliedMeters: Float,
        targetMeters: Float,
        thresholdMeters: Float = DOF_FOCUS_UPDATE_THRESHOLD_METERS,
    ): Boolean {
        if (!targetMeters.isFinite()) return false
        if (!appliedMeters.isFinite()) return true
        return abs(appliedMeters - targetMeters) >= thresholdMeters
    }

    /**
     * Map scalar `-1..+1` 3-way balance controls to Filament's `shadowsMidtonesHighlights` float4 arrays:
     * RGB channel multipliers centered at `1.0` plus luminance weight `w` centered at `0.0`.
     * Negative values shift toward cool/deep teal; positive values shift toward warm/lifted amber.
     */
    fun threeWayWeights(grade: ResolvedCinematicGrade): ThreeWayColorGradeArrays = ThreeWayColorGradeArrays(
        shadows = balanceToFloat4(grade.shadowsBalance),
        midtones = balanceToFloat4(grade.midtonesBalance),
        highlights = balanceToFloat4(grade.highlightsBalance),
        ranges = floatArrayOf(0f, 0.333f, 0.550f, 1f),
    )

    private fun balanceToFloat4(balance: Float): FloatArray {
        val b = if (balance.isFinite()) balance.coerceIn(-1f, 1f) else 0f
        if (abs(b) < 1e-4f) return floatArrayOf(1f, 1f, 1f, 0f)
        return floatArrayOf(
            (1f + b * 0.18f).coerceIn(0.5f, 1.5f),
            (1f + b * 0.04f).coerceIn(0.5f, 1.5f),
            (1f - b * 0.18f).coerceIn(0.5f, 1.5f),
            (b * 0.35f).coerceIn(-0.5f, 0.5f),
        )
    }
}

/** Validated JSON codec for persisting active [CinematicLookSettings] and named [SavedLookPreset] lists. */
object CinematicLookCodec {
    private val json = Json { ignoreUnknownKeys = true }

    fun encodeSettings(settings: CinematicLookSettings): String = settingsToJsonObject(settings.sanitized()).toString()

    fun decodeSettings(raw: String?): CinematicLookSettings {
        if (raw.isNullOrBlank()) return CinematicLookSettings.DEFAULT
        val obj = runCatching { json.parseToJsonElement(raw) }.getOrNull() as? JsonObject
            ?: return CinematicLookSettings.DEFAULT
        return jsonObjectToSettings(obj)
    }

    fun encodePresets(presets: List<SavedLookPreset>): String {
        val safeList = presets
            .asSequence()
            .map { it.sanitized() }
            .take(SavedLookPreset.MAX_SAVED_LOOK_PRESETS)
            .toList()
        val arr = buildJsonArray {
            for (preset in safeList) {
                addJsonObject {
                    put("id", preset.id)
                    put("name", preset.name)
                    put("settings", settingsToJsonObject(preset.settings))
                }
            }
        }
        return arr.toString()
    }

    fun decodePresets(raw: String?): List<SavedLookPreset> {
        if (raw.isNullOrBlank()) return emptyList()
        val root = runCatching { json.parseToJsonElement(raw) }.getOrNull() as? JsonArray ?: return emptyList()
        val out = ArrayList<SavedLookPreset>(minOf(root.size, SavedLookPreset.MAX_SAVED_LOOK_PRESETS))
        val seenNames = HashSet<String>()
        for (elem in root) {
            if (out.size >= SavedLookPreset.MAX_SAVED_LOOK_PRESETS) break
            val obj = elem as? JsonObject ?: continue
            val name = obj.stringOrNull("name")?.trim()?.take(SavedLookPreset.MAX_NAME_LENGTH)
            if (name.isNullOrEmpty() || !seenNames.add(name.lowercase())) continue
            val id = obj.stringOrNull("id")?.trim()?.take(64).orEmpty().ifEmpty { name }
            val settingsObj = obj["settings"] as? JsonObject ?: continue
            out += SavedLookPreset(
                id = id,
                name = name,
                settings = jsonObjectToSettings(settingsObj),
            ).sanitized()
        }
        return out
    }

    private fun settingsToJsonObject(s: CinematicLookSettings): JsonObject = buildJsonObject {
        put("lookFilter", s.lookFilter.name)
        put("toneMapper", s.toneMapper.name)
        put("exposureEv", s.exposureEv)
        put("contrast", s.contrast)
        put("saturation", s.saturation)
        put("temperature", s.temperature)
        put("tint", s.tint)
        put("shadowsBalance", s.shadowsBalance)
        put("midtonesBalance", s.midtonesBalance)
        put("highlightsBalance", s.highlightsBalance)
        put("dofEnabled", s.dofEnabled)
        put("dofFocusMode", s.dofFocusMode.name)
        put("dofFocusDistanceMeters", s.dofFocusDistanceMeters)
        put("dofApertureFStop", s.dofApertureFStop)
        put("vignetteEnabled", s.vignetteEnabled)
        put("vignetteMidPoint", s.vignetteMidPoint)
        put("vignetteRoundness", s.vignetteRoundness)
        put("vignetteFeather", s.vignetteFeather)
        put("isolateSelfOnly", s.isolateSelfOnly)
        put("studioBackdrop", s.studioBackdrop.name)
        put("bloomAnamorphism", s.bloomAnamorphism)
        put("bloomLensFlare", s.bloomLensFlare)
        putJsonObject("studioLight") {
            put("enabled", s.studioLight.enabled)
            put("placement", s.studioLight.placement.name)
            put("intensityCandela", s.studioLight.intensityCandela)
            put("colorTemperatureKelvin", s.studioLight.colorTemperatureKelvin)
        }
    }

    private fun jsonObjectToSettings(obj: JsonObject): CinematicLookSettings {
        val filterName = obj.stringOrNull("lookFilter")
        val toneName = obj.stringOrNull("toneMapper")
        val backdropName = obj.stringOrNull("studioBackdrop")
        val focusModeName = obj.stringOrNull("dofFocusMode")
        return CinematicLookSettings(
            lookFilter = PhotoLookFilter.entries.firstOrNull { it.name == filterName } ?: PhotoLookFilter.NEUTRAL,
            toneMapper = ToneMapperCurve.entries.firstOrNull { it.name == toneName } ?: ToneMapperCurve.NEUTRAL,
            exposureEv = obj.floatOrNull("exposureEv") ?: 0f,
            contrast = obj.floatOrNull("contrast") ?: 1.0f,
            saturation = obj.floatOrNull("saturation") ?: 1.0f,
            temperature = obj.floatOrNull("temperature") ?: 0f,
            tint = obj.floatOrNull("tint") ?: 0f,
            shadowsBalance = obj.floatOrNull("shadowsBalance") ?: 0f,
            midtonesBalance = obj.floatOrNull("midtonesBalance") ?: 0f,
            highlightsBalance = obj.floatOrNull("highlightsBalance") ?: 0f,
            dofEnabled = obj.booleanOrNull("dofEnabled") ?: false,
            dofFocusMode = DofFocusMode.entries.firstOrNull { it.name == focusModeName } ?: DofFocusMode.AUTO,
            dofFocusDistanceMeters = obj.floatOrNull("dofFocusDistanceMeters")
                ?: CinematicLook.DEFAULT_DOF_FOCUS_DISTANCE_METERS,
            dofApertureFStop = obj.floatOrNull("dofApertureFStop") ?: 2.8f,
            vignetteEnabled = obj.booleanOrNull("vignetteEnabled") ?: false,
            vignetteMidPoint = obj.floatOrNull("vignetteMidPoint") ?: 0.5f,
            vignetteRoundness = obj.floatOrNull("vignetteRoundness") ?: 0.5f,
            vignetteFeather = obj.floatOrNull("vignetteFeather") ?: 0.5f,
            isolateSelfOnly = obj.booleanOrNull("isolateSelfOnly") ?: false,
            studioBackdrop = StudioBackdropMode.entries.firstOrNull { it.name == backdropName } ?: StudioBackdropMode.WORLD,
            studioLight = jsonObjectToStudioLight(obj["studioLight"] as? JsonObject),
            bloomAnamorphism = obj.floatOrNull("bloomAnamorphism") ?: CinematicLook.DEFAULT_BLOOM_ANAMORPHISM,
            bloomLensFlare = obj.booleanOrNull("bloomLensFlare") ?: false,
        ).sanitized()
    }

    private fun jsonObjectToStudioLight(obj: JsonObject?): StudioLightState {
        if (obj == null) return StudioLightState.DEFAULT
        val placementName = obj.stringOrNull("placement")
        return StudioLightState(
            enabled = obj.booleanOrNull("enabled") ?: false,
            placement = StudioLightPlacement.entries.firstOrNull { it.name == placementName }
                ?: StudioLightPlacement.KEY,
            intensityCandela = obj.floatOrNull("intensityCandela")
                ?: StudioLightState.DEFAULT_INTENSITY_CANDELA,
            colorTemperatureKelvin = obj.floatOrNull("colorTemperatureKelvin")
                ?: StudioLightState.DEFAULT_COLOR_TEMPERATURE_KELVIN,
        ).sanitized()
    }

    private fun JsonObject.stringOrNull(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

    private fun JsonObject.floatOrNull(key: String): Float? = (this[key] as? JsonPrimitive)?.floatOrNull?.takeIf { it.isFinite() }

    private fun JsonObject.booleanOrNull(key: String): Boolean? = (this[key] as? JsonPrimitive)?.booleanOrNull
}
