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
    val dofFocusDistanceMeters: Float = 4.0f,
    val dofApertureFStop: Float = 2.8f,
    val isolateSelfOnly: Boolean = false,
    val studioBackdrop: StudioBackdropMode = StudioBackdropMode.WORLD,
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
        dofFocusDistanceMeters = dofFocusDistanceMeters.finiteOr(4.0f).coerceIn(0.5f, 120f),
        dofApertureFStop = dofApertureFStop.finiteOr(2.8f).coerceIn(1.4f, 16f),
        isolateSelfOnly = isolateSelfOnly,
        studioBackdrop = studioBackdrop,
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

/** Resolved clamped parameters ready for Filament `ColorGrading` and `View.DepthOfFieldOptions`. */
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
        val focusDist = safe.dofFocusDistanceMeters.coerceIn(0.5f, 120f)
        val fStop = safe.dofApertureFStop.coerceIn(1.4f, 16f)
        // Smaller f-stop -> stronger Circle-of-Confusion bokeh scale for Filament's mobile DoF pass.
        val cocScale = (2.8f / fStop).coerceIn(0.18f, 2.2f)

        val needsPost = safe.dofEnabled ||
            safe.lookFilter != PhotoLookFilter.NEUTRAL ||
            safe.toneMapper != ToneMapperCurve.NEUTRAL ||
            abs(exposure) > 0.02f ||
            abs(contrast - 1f) > 0.02f ||
            abs(saturation - 1f) > 0.02f ||
            abs(temperature) > 0.02f ||
            abs(tint) > 0.02f ||
            abs(shadows) > 0.02f ||
            abs(midtones) > 0.02f ||
            abs(highlights) > 0.02f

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
        )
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
        put("dofFocusDistanceMeters", s.dofFocusDistanceMeters)
        put("dofApertureFStop", s.dofApertureFStop)
        put("isolateSelfOnly", s.isolateSelfOnly)
        put("studioBackdrop", s.studioBackdrop.name)
    }

    private fun jsonObjectToSettings(obj: JsonObject): CinematicLookSettings {
        val filterName = obj.stringOrNull("lookFilter")
        val toneName = obj.stringOrNull("toneMapper")
        val backdropName = obj.stringOrNull("studioBackdrop")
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
            dofFocusDistanceMeters = obj.floatOrNull("dofFocusDistanceMeters") ?: 4.0f,
            dofApertureFStop = obj.floatOrNull("dofApertureFStop") ?: 2.8f,
            isolateSelfOnly = obj.booleanOrNull("isolateSelfOnly") ?: false,
            studioBackdrop = StudioBackdropMode.entries.firstOrNull { it.name == backdropName } ?: StudioBackdropMode.WORLD,
        ).sanitized()
    }

    private fun JsonObject.stringOrNull(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

    private fun JsonObject.floatOrNull(key: String): Float? = (this[key] as? JsonPrimitive)?.floatOrNull?.takeIf { it.isFinite() }

    private fun JsonObject.booleanOrNull(key: String): Boolean? = (this[key] as? JsonPrimitive)?.booleanOrNull
}
