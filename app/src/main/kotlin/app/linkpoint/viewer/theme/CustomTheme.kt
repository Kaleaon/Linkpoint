package app.linkpoint.viewer.theme

import androidx.annotation.StringRes
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import app.linkpoint.viewer.R
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import java.util.Locale
import kotlin.io.encoding.Base64
import kotlin.math.roundToInt

/**
 * Editable custom theme token definition matching upstream `EDITABLE_THEME_TOKENS`
 * in `linkpoint-design/docs/react/src/theme/customTheme.js`.
 */
@Immutable
data class EditableThemeToken(
    val key: String,
    @param:StringRes val labelRes: Int,
    val optional: Boolean = false,
)

/**
 * Audited foreground/background pair matching upstream `CUSTOM_THEME_CONTRAST_PAIRS`.
 */
@Immutable
data class ThemeContrastPair(
    @param:StringRes val labelRes: Int,
    val foregroundKey: String,
    val backgroundKey: String,
)

/**
 * Live contrast warning emitted when a raw token pair falls below WCAG AA (4.5:1).
 */
@Immutable
data class ThemeContrastWarning(
    @param:StringRes val labelRes: Int,
    val foregroundKey: String,
    val backgroundKey: String,
    val ratio: Double,
)

/**
 * Version 1 custom theme payload compatible with upstream `linkpoint-design`.
 */
@Immutable
data class CustomTheme(
    val version: Int = CustomThemeCodec.SCHEMA_VERSION,
    val active: Boolean = true,
    val name: String = CustomThemeCodec.DEFAULT_THEME_NAME,
    val colors: Map<String, String> = emptyMap(),
)

/**
 * Structured validation failure returned by [CustomThemeCodec.validateThemeJson].
 * Formatted into localized user-facing text by Compose UI via `stringResource`.
 */
@Immutable
sealed interface ThemeValidationError {
    data object EmptyInput : ThemeValidationError
    data class FileTooLarge(val sizeKb: Int, val maxKb: Int) : ThemeValidationError
    data class InvalidJsonSyntax(val detail: String?) : ThemeValidationError
    data class NonObjectRoot(val actualType: String) : ThemeValidationError
    data class UnsupportedVersion(
        val version: String,
        val supportedVersion: Int = CustomThemeCodec.SCHEMA_VERSION,
    ) : ThemeValidationError
    data object MissingColorsObject : ThemeValidationError
    data class MissingRequiredToken(
        val tokenKey: String,
        @param:StringRes val labelRes: Int,
    ) : ThemeValidationError
    data class NonStringToken(val tokenKey: String, val actualType: String) : ThemeValidationError
    data class InvalidHexColor(val tokenKey: String, val rawValue: String) : ThemeValidationError
}

/**
 * Diagnostic result returned by [CustomThemeCodec.validateThemeJson].
 */
@Immutable
data class ThemeValidationResult(
    val valid: Boolean,
    val errors: List<ThemeValidationError>,
    val theme: CustomTheme?,
)

/**
 * Pure Kotlin/Compose implementation of the upstream Linkpoint v1 custom theme schema,
 * validator (`themeValidator.js`), 34-pair WCAG AA contrast auditor and surface token
 * derivation (`customTheme.js`), base64url share codec, and [PaletteDef] merge helper.
 */
object CustomThemeCodec {
    const val SCHEMA_VERSION: Int = 1
    const val MAX_THEME_FILE_SIZE: Int = 500 * 1024 // 500 KB
    const val MAX_THEME_NAME_LENGTH: Int = 48
    const val DEFAULT_THEME_NAME: String = "My Linkpoint theme"
    const val CONTRAST_AA_MIN: Double = ColorContrast.WCAG_AA_TEXT
    const val SHARE_LINK_PREFIX: String = "https://linkpoint.app/?theme="

    private val HEX_REGEX = Regex("^#([0-9a-fA-F]{3}|[0-9a-fA-F]{6})$")
    private val HEX_SHORT_REGEX = Regex("^#[0-9a-fA-F]{3}$")

    val OPTIONAL_THEME_TOKENS: Set<String> = setOf(
        "onerr",
        "onok",
        "onwarn",
        "muted",
    )

    val EDITABLE_THEME_TOKENS: List<EditableThemeToken> = listOf(
        EditableThemeToken("pri", R.string.theme_studio_token_pri),
        EditableThemeToken("sec", R.string.theme_studio_token_sec),
        EditableThemeToken("sec2", R.string.theme_studio_token_sec2),
        EditableThemeToken("bg", R.string.theme_studio_token_bg),
        EditableThemeToken("surf", R.string.theme_studio_token_surf),
        EditableThemeToken("surf2", R.string.theme_studio_token_surf2),
        EditableThemeToken("ink", R.string.theme_studio_token_ink),
        EditableThemeToken("ink2", R.string.theme_studio_token_ink2),
        EditableThemeToken("ok", R.string.theme_studio_token_ok),
        EditableThemeToken("warn", R.string.theme_studio_token_warn),
        EditableThemeToken("err", R.string.theme_studio_token_err),
        EditableThemeToken("onerr", R.string.theme_studio_token_onerr, optional = true),
        EditableThemeToken("onok", R.string.theme_studio_token_onok, optional = true),
        EditableThemeToken("onwarn", R.string.theme_studio_token_onwarn, optional = true),
        EditableThemeToken("muted", R.string.theme_studio_token_muted, optional = true),
    )

    val CUSTOM_THEME_CONTRAST_PAIRS: List<ThemeContrastPair> = listOf(
        ThemeContrastPair(R.string.theme_studio_contrast_ink_bg, "ink", "bg"),
        ThemeContrastPair(R.string.theme_studio_contrast_ink_surf, "ink", "surf"),
        ThemeContrastPair(R.string.theme_studio_contrast_ink_surf2, "ink", "surf2"),
        ThemeContrastPair(
            R.string.theme_studio_contrast_ink_surface_container_low,
            "ink",
            "surfaceContainerLow",
        ),
        ThemeContrastPair(
            R.string.theme_studio_contrast_ink_surface_container,
            "ink",
            "surfaceContainer",
        ),
        ThemeContrastPair(
            R.string.theme_studio_contrast_ink_surface_container_high,
            "ink",
            "surfaceContainerHigh",
        ),
        ThemeContrastPair(R.string.theme_studio_contrast_ink_pric, "ink", "priC"),
        ThemeContrastPair(R.string.theme_studio_contrast_ink2_bg, "ink2", "bg"),
        ThemeContrastPair(R.string.theme_studio_contrast_ink2_surf, "ink2", "surf"),
        ThemeContrastPair(R.string.theme_studio_contrast_ink2_surf2, "ink2", "surf2"),
        ThemeContrastPair(
            R.string.theme_studio_contrast_ink2_surface_container_low,
            "ink2",
            "surfaceContainerLow",
        ),
        ThemeContrastPair(
            R.string.theme_studio_contrast_ink2_surface_container,
            "ink2",
            "surfaceContainer",
        ),
        ThemeContrastPair(
            R.string.theme_studio_contrast_ink2_surface_container_high,
            "ink2",
            "surfaceContainerHigh",
        ),
        ThemeContrastPair(R.string.theme_studio_contrast_muted_bg, "muted", "bg"),
        ThemeContrastPair(R.string.theme_studio_contrast_muted_surf, "muted", "surf"),
        ThemeContrastPair(R.string.theme_studio_contrast_muted_surf2, "muted", "surf2"),
        ThemeContrastPair(R.string.theme_studio_contrast_pri_bg, "pri", "bg"),
        ThemeContrastPair(R.string.theme_studio_contrast_pri_surf, "pri", "surf"),
        ThemeContrastPair(R.string.theme_studio_contrast_sec_bg, "sec", "bg"),
        ThemeContrastPair(R.string.theme_studio_contrast_sec_surf, "sec", "surf"),
        ThemeContrastPair(R.string.theme_studio_contrast_sec2_bg, "sec2", "bg"),
        ThemeContrastPair(R.string.theme_studio_contrast_sec2_surf, "sec2", "surf"),
        ThemeContrastPair(R.string.theme_studio_contrast_ok_bg, "ok", "bg"),
        ThemeContrastPair(R.string.theme_studio_contrast_ok_surf, "ok", "surf"),
        ThemeContrastPair(R.string.theme_studio_contrast_ok_surf2, "ok", "surf2"),
        ThemeContrastPair(R.string.theme_studio_contrast_warn_bg, "warn", "bg"),
        ThemeContrastPair(R.string.theme_studio_contrast_warn_surf, "warn", "surf"),
        ThemeContrastPair(R.string.theme_studio_contrast_warn_surf2, "warn", "surf2"),
        ThemeContrastPair(R.string.theme_studio_contrast_err_bg, "err", "bg"),
        ThemeContrastPair(R.string.theme_studio_contrast_err_surf, "err", "surf"),
        ThemeContrastPair(R.string.theme_studio_contrast_err_surf2, "err", "surf2"),
        ThemeContrastPair(R.string.theme_studio_contrast_onok_ok, "onok", "ok"),
        ThemeContrastPair(R.string.theme_studio_contrast_onwarn_warn, "onwarn", "warn"),
        ThemeContrastPair(R.string.theme_studio_contrast_onerr_err, "onerr", "err"),
    )

    /** Normalizes a 3-digit or 6-digit hex color (`#RGB` -> `#RRGGBB`, uppercase). */
    fun normalizeHexColor(hex: String): String {
        val trimmed = hex.trim()
        if (HEX_SHORT_REGEX.matches(trimmed)) {
            val r = trimmed[1]
            val g = trimmed[2]
            val b = trimmed[3]
            return "#$r$r$g$g$b$b".uppercase(Locale.US)
        }
        return trimmed.uppercase(Locale.US)
    }

    /** Returns true when [hex] is a valid `#RGB` or `#RRGGBB` color string. */
    fun isValidHexColor(hex: String): Boolean = HEX_REGEX.matches(hex.trim())

    /** Parses a `#RGB` or `#RRGGBB` string into an opaque ARGB [Long] (`0xFFRRGGBB`), or null if invalid. */
    fun parseHexToArgbLong(hex: String): Long? {
        if (!isValidHexColor(hex)) return null
        val normalized = normalizeHexColor(hex)
        val rgb = normalized.substring(1).toLongOrNull(16) ?: return null
        return 0xFF000000L or rgb
    }

    /** Parses a `#RGB` or `#RRGGBB` string into a Compose [Color], or null if invalid. */
    fun parseHexToColor(hex: String): Color? = parseHexToArgbLong(hex)?.let(::Color)

    /** Formats an opaque ARGB [Long] (`0xFFRRGGBB`) as uppercase `#RRGGBB`. */
    fun argbLongToHex(argb: Long): String {
        val rgb = argb and 0xFFFFFFL
        return String.format(Locale.US, "#%06X", rgb)
    }

    /** Formats a Compose [Color] as uppercase `#RRGGBB`. */
    fun colorToHex(color: Color): String {
        val r = (color.red.coerceIn(0f, 1f) * 255f).roundToInt().coerceIn(0, 255)
        val g = (color.green.coerceIn(0f, 1f) * 255f).roundToInt().coerceIn(0, 255)
        val b = (color.blue.coerceIn(0f, 1f) * 255f).roundToInt().coerceIn(0, 255)
        return String.format(Locale.US, "#%02X%02X%02X", r, g, b)
    }

    /**
     * Trims and caps a custom theme name to [MAX_THEME_NAME_LENGTH] characters,
     * falling back to [DEFAULT_THEME_NAME] when blank.
     */
    fun normalizeThemeName(raw: String?): String = raw
        ?.trim()
        ?.take(MAX_THEME_NAME_LENGTH)
        ?.ifEmpty { DEFAULT_THEME_NAME }
        ?: DEFAULT_THEME_NAME

    private val themeCompactJson = Json {
        encodeDefaults = true
    }

    @OptIn(ExperimentalSerializationApi::class)
    private val themePrettyJson = Json {
        prettyPrint = true
        prettyPrintIndent = "  "
        encodeDefaults = true
    }

    @Serializable
    private data class CustomThemeDto(
        val version: Int,
        val active: Boolean,
        val name: String,
        val colors: Map<String, String>,
    )

    private fun rootTypeName(element: JsonElement): String = when (element) {
        is JsonNull -> "null"

        is JsonArray -> "Array"

        is JsonObject -> "JSONObject"

        is JsonPrimitive -> when {
            element.isString -> "String"
            element.content == "true" || element.content == "false" -> "Boolean"
            element.content.toIntOrNull() != null -> "Int"
            element.content.toLongOrNull() != null -> "Long"
            element.content.toDoubleOrNull() != null -> "Double"
            else -> "unknown"
        }
    }

    private fun tokenTypeName(element: JsonElement?): String = when (element) {
        null, is JsonNull -> "null"

        is JsonArray -> "JSONArray"

        is JsonObject -> "JSONObject"

        is JsonPrimitive -> when {
            element.isString -> "String"
            element.content == "true" || element.content == "false" -> "Boolean"
            element.content.toIntOrNull() != null -> "Integer"
            element.content.toLongOrNull() != null -> "Long"
            element.content.toDoubleOrNull() != null -> "Double"
            else -> "Object"
        }
    }

    /**
     * Validates a version 1 theme JSON payload matching upstream `validateThemeJson`.
     */
    fun validateThemeJson(
        jsonInput: String?,
        maxBytes: Int = MAX_THEME_FILE_SIZE,
    ): ThemeValidationResult {
        if (jsonInput.isNullOrEmpty()) {
            return ThemeValidationResult(
                valid = false,
                errors = listOf(ThemeValidationError.EmptyInput),
                theme = null,
            )
        }

        val byteLength = maxOf(jsonInput.length, jsonInput.toByteArray(Charsets.UTF_8).size)
        if (byteLength > maxBytes) {
            val sizeKb = (byteLength / 1024.0).roundToInt()
            val maxKb = (maxBytes / 1024.0).roundToInt()
            return ThemeValidationResult(
                valid = false,
                errors = listOf(ThemeValidationError.FileTooLarge(sizeKb = sizeKb, maxKb = maxKb)),
                theme = null,
            )
        }

        val parsedElem: JsonElement = try {
            themeCompactJson.parseToJsonElement(jsonInput)
        } catch (err: SerializationException) {
            return ThemeValidationResult(
                valid = false,
                errors = listOf(ThemeValidationError.InvalidJsonSyntax(detail = err.message)),
                theme = null,
            )
        } catch (err: IllegalArgumentException) {
            return ThemeValidationResult(
                valid = false,
                errors = listOf(ThemeValidationError.InvalidJsonSyntax(detail = err.message)),
                theme = null,
            )
        }

        if (parsedElem !is JsonObject) {
            return ThemeValidationResult(
                valid = false,
                errors = listOf(ThemeValidationError.NonObjectRoot(actualType = rootTypeName(parsedElem))),
                theme = null,
            )
        }

        val errors = mutableListOf<ThemeValidationError>()

        if ("version" in parsedElem) {
            val versionVal = parsedElem["version"]
            val isVersionOne = versionVal is JsonPrimitive &&
                !versionVal.isString &&
                versionVal !is JsonNull &&
                versionVal.doubleOrNull == SCHEMA_VERSION.toDouble()
            if (!isVersionOne) {
                val versionText = when (versionVal) {
                    null, is JsonNull -> "null"
                    is JsonPrimitive -> versionVal.content
                    else -> versionVal.toString()
                }
                errors += ThemeValidationError.UnsupportedVersion(
                    version = versionText,
                    supportedVersion = SCHEMA_VERSION,
                )
            }
        }

        val colorsVal = parsedElem["colors"]
        if (colorsVal !is JsonObject) {
            errors += ThemeValidationError.MissingColorsObject
        } else {
            for (token in EDITABLE_THEME_TOKENS) {
                val rawVal = colorsVal[token.key]
                val present = rawVal != null && rawVal !is JsonNull
                if (!present) {
                    if (!token.optional) {
                        errors += ThemeValidationError.MissingRequiredToken(
                            tokenKey = token.key,
                            labelRes = token.labelRes,
                        )
                    }
                } else if (rawVal !is JsonPrimitive || !rawVal.isString) {
                    errors += ThemeValidationError.NonStringToken(
                        tokenKey = token.key,
                        actualType = tokenTypeName(rawVal),
                    )
                } else if (!HEX_REGEX.matches(rawVal.content.trim())) {
                    errors += ThemeValidationError.InvalidHexColor(
                        tokenKey = token.key,
                        rawValue = rawVal.content,
                    )
                }
            }
        }

        if (errors.isNotEmpty()) {
            return ThemeValidationResult(
                valid = false,
                errors = errors,
                theme = null,
            )
        }

        val colorsObj = colorsVal as JsonObject
        val normalizedColors = LinkedHashMap<String, String>(EDITABLE_THEME_TOKENS.size)
        for (token in EDITABLE_THEME_TOKENS) {
            val rawVal = colorsObj[token.key]
            if (rawVal is JsonPrimitive && rawVal.isString) {
                normalizedColors[token.key] = normalizeHexColor(rawVal.content)
            }
        }

        val nameElem = parsedElem["name"]
        val rawName = when {
            nameElem == null || nameElem is JsonNull -> null
            nameElem is JsonPrimitive -> nameElem.content
            else -> nameElem.toString()
        }
        val themeName = normalizeThemeName(rawName)

        return ThemeValidationResult(
            valid = true,
            errors = emptyList(),
            theme = CustomTheme(
                version = SCHEMA_VERSION,
                active = true,
                name = themeName,
                colors = normalizedColors,
            ),
        )
    }

    /** Serializes [theme] into version 1 JSON compatible with upstream `validateThemeJson`. */
    fun toJsonString(theme: CustomTheme, pretty: Boolean = true): String {
        val colorsMap = LinkedHashMap<String, String>(EDITABLE_THEME_TOKENS.size)
        for (token in EDITABLE_THEME_TOKENS) {
            val hex = theme.colors[token.key] ?: continue
            if (isValidHexColor(hex)) {
                colorsMap[token.key] = normalizeHexColor(hex)
            }
        }
        val dto = CustomThemeDto(
            version = SCHEMA_VERSION,
            active = theme.active,
            name = normalizeThemeName(theme.name),
            colors = colorsMap,
        )
        return (if (pretty) themePrettyJson else themeCompactJson).encodeToString(CustomThemeDto.serializer(), dto)
    }

    /** Safely parses a persisted JSON string from [app.linkpoint.viewer.data.Prefs], returning null if absent or invalid. */
    fun parsePersistedOrNull(rawJson: String?): CustomTheme? {
        if (rawJson.isNullOrBlank()) return null
        val result = validateThemeJson(rawJson)
        return if (result.valid) result.theme else null
    }

    /** Encodes [theme] as an unpadded base64url string matching upstream `encodeSharedTheme`. */
    fun encodeSharedTheme(theme: CustomTheme): String {
        val compactJson = toJsonString(theme, pretty = false)
        return Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT_OPTIONAL)
            .encode(compactJson.toByteArray(Charsets.UTF_8))
    }

    /** Formats a shareable URL containing the base64url encoded theme payload. */
    fun encodeShareLink(theme: CustomTheme): String = "$SHARE_LINK_PREFIX${encodeSharedTheme(theme)}"

    /**
     * Decodes a raw base64url payload or a share link (`?theme=...` / `#theme=...`)
     * into a validated [CustomTheme], or returns null on any error.
     */
    fun decodeSharedTheme(value: String?): CustomTheme? {
        if (value.isNullOrBlank()) return null
        val trimmed = value.trim()
        val token = extractSharePayload(trimmed)
        if (token.isBlank()) return null
        return runCatching {
            val bytes = Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT_OPTIONAL).decode(token)
            val json = bytes.toString(Charsets.UTF_8)
            val result = validateThemeJson(json)
            if (result.valid) result.theme else null
        }.getOrNull()
    }

    private fun extractSharePayload(input: String): String {
        val queryIndex = input.indexOf("theme=")
        if (queryIndex < 0) return input
        val after = input.substring(queryIndex + "theme=".length)
        return after.substringBefore('&').substringBefore('#').trim()
    }

    /**
     * Resolves all 15 editable token `#RRGGBB` hex values from a base [PaletteDef],
     * deriving AA-compliant defaults for optional tokens (`onerr`, `onok`, `onwarn`, `muted`)
     * when not explicitly stored in `palette.c`.
     */
    fun fallbackColorsForPalette(palette: PaletteDef): Map<String, String> {
        val bg = Color(palette.c.getValue("bg"))
        val surf = Color(palette.c.getValue("surf"))
        val surf2 = Color(palette.surfaceContainerHigh ?: palette.c.getValue("surf2"))
        val ink = Color(palette.c.getValue("ink"))
        val ink2 = Color(palette.c.getValue("ink2"))
        val ok = Color(palette.c.getValue("ok"))
        val warn = Color(palette.c.getValue("warn"))
        val err = Color(palette.c.getValue("err"))

        val derivedOnErr = palette.c["onerr"]?.let(::Color)
            ?: ColorContrast.bestOnColor(
                container = err,
                preferred = if (palette.light) Color.White else bg,
                alternate = ink,
                minRatio = ColorContrast.WCAG_AA_TEXT,
            )
        val derivedOnOk = palette.c["onok"]?.let(::Color)
            ?: ColorContrast.bestOnColor(
                container = ok,
                preferred = bg,
                alternate = ink,
                minRatio = ColorContrast.WCAG_AA_TEXT,
            )
        val derivedOnWarn = palette.c["onwarn"]?.let(::Color)
            ?: ColorContrast.bestOnColor(
                container = warn,
                preferred = bg,
                alternate = ink,
                minRatio = ColorContrast.WCAG_AA_TEXT,
            )
        val derivedMuted = palette.c["muted"]?.let(::Color)
            ?: ColorContrast.ensureMinContrastAgainstAll(
                fg = ColorContrast.blend(ink2, surf, 0.20f),
                backgrounds = listOf(bg, surf, surf2),
                minRatio = ColorContrast.WCAG_AA_TEXT,
            )

        val result = LinkedHashMap<String, String>(EDITABLE_THEME_TOKENS.size)
        for (token in EDITABLE_THEME_TOKENS) {
            val hex = when (token.key) {
                "onerr" -> colorToHex(derivedOnErr)
                "onok" -> colorToHex(derivedOnOk)
                "onwarn" -> colorToHex(derivedOnWarn)
                "muted" -> colorToHex(derivedMuted)
                else -> palette.c[token.key]?.let(::argbLongToHex) ?: colorToHex(ink)
            }
            result[token.key] = hex
        }
        return result
    }

    /** Seeds a [CustomTheme] from a built-in [PaletteDef]. */
    fun themeFromPalette(
        palette: PaletteDef,
        name: String = palette.name,
        active: Boolean = false,
    ): CustomTheme = CustomTheme(
        version = SCHEMA_VERSION,
        active = active,
        name = normalizeThemeName(name),
        colors = fallbackColorsForPalette(palette),
    )

    /**
     * Infers light polarity by comparing foreground [ink] luminance against [surf] and [bg]
     * luminance, falling back to [fallbackLight] when ink/surface polarity is ambiguous or
     * [ink] is unavailable.
     */
    internal fun inferLightPolarity(
        bg: Color,
        surf: Color,
        ink: Color?,
        fallbackLight: Boolean? = null,
    ): Boolean {
        val bgLum = ColorContrast.relativeLuminance(bg)
        val surfLum = ColorContrast.relativeLuminance(surf)
        if (ink != null) {
            val inkLum = ColorContrast.relativeLuminance(ink)
            val darkerThanBoth = inkLum < surfLum && inkLum < bgLum
            val lighterThanBoth = inkLum > surfLum && inkLum > bgLum
            if (darkerThanBoth) return true
            if (lighterThanBoth) return false
            if (fallbackLight != null) return fallbackLight
            val surfaceMidLum = (bgLum + surfLum) / 2.0
            if (inkLum != surfaceMidLum) return inkLum < surfaceMidLum
        }
        return fallbackLight ?: (surfLum >= 0.5)
    }

    /**
     * Derives Material 3 tonal surface container tokens (`surfaceDim` through `surfaceBright`)
     * plus `priC`, `onpriC`, and `outv` from custom theme colors, matching upstream
     * `deriveCustomSurfaceTokens` in `linkpoint-design/docs/react/src/theme/customTheme.js`.
     */
    fun deriveCustomSurfaceTokens(
        colors: Map<String, String>,
        fallbackLight: Boolean? = null,
    ): Map<String, String> {
        val bgHex = colors["bg"]?.takeIf(::isValidHexColor)
            ?: colors["surf"]?.takeIf(::isValidHexColor)
        val surfHex = colors["surf"]?.takeIf(::isValidHexColor) ?: bgHex
        val surf2Hex = colors["surf2"]?.takeIf(::isValidHexColor) ?: surfHex

        if (bgHex == null || surfHex == null || surf2Hex == null) return emptyMap()

        val bg = parseHexToColor(bgHex) ?: return emptyMap()
        val surf = parseHexToColor(surfHex) ?: return emptyMap()
        val surf2 = parseHexToColor(surf2Hex) ?: return emptyMap()
        val pri = colors["pri"]?.let(::parseHexToColor)
        val ink = colors["ink"]?.let(::parseHexToColor)
        val ink2 = colors["ink2"]?.let(::parseHexToColor) ?: ink

        val isLight = inferLightPolarity(bg = bg, surf = surf, ink = ink, fallbackLight = fallbackLight)
        val surfLum = ColorContrast.relativeLuminance(surf)
        val surf2Lum = ColorContrast.relativeLuminance(surf2)
        val sameSurface = normalizeHexColor(surfHex) == normalizeHexColor(surf2Hex)

        val surfaceDim: Color
        val surfaceBright: Color
        val surfaceContainerLowest: Color
        val surfaceContainerLow: Color
        val surfaceContainer: Color
        val surfaceContainerHigh: Color
        val surfaceContainerHighest: Color

        if (isLight) {
            val lightAnchor = if (surfLum >= surf2Lum) surf else surf2
            val darkAnchor = if (surfLum >= surf2Lum) surf2 else surf
            surfaceBright = ColorContrast.blend(lightAnchor, Color.White, 0.35f)
            surfaceContainerLowest = ColorContrast.blend(lightAnchor, Color.White, 0.5f)
            if (sameSurface) {
                surfaceContainerLow = ColorContrast.blend(lightAnchor, Color.Black, 0.02f)
                surfaceContainer = ColorContrast.blend(lightAnchor, Color.Black, 0.04f)
                surfaceContainerHigh = ColorContrast.blend(lightAnchor, Color.Black, 0.07f)
                surfaceContainerHighest = ColorContrast.blend(darkAnchor, Color.Black, 0.10f)
                surfaceDim = ColorContrast.blend(darkAnchor, Color.Black, 0.12f)
            } else {
                surfaceContainerLow = ColorContrast.blend(lightAnchor, darkAnchor, 0.18f)
                surfaceContainer = ColorContrast.blend(lightAnchor, darkAnchor, 0.45f)
                surfaceContainerHigh = ColorContrast.blend(lightAnchor, darkAnchor, 0.78f)
                surfaceContainerHighest = ColorContrast.blend(darkAnchor, Color.Black, 0.04f)
                surfaceDim = ColorContrast.blend(darkAnchor, Color.Black, 0.08f)
            }
        } else {
            val lowAnchor = if (surfLum <= surf2Lum) surf else surf2
            val highAnchor = if (surfLum <= surf2Lum) surf2 else surf
            surfaceDim = ColorContrast.blend(bg, Color.Black, 0.15f)
            surfaceContainerLowest = ColorContrast.blend(bg, Color.Black, 0.20f)
            if (sameSurface) {
                surfaceContainerLow = ColorContrast.blend(lowAnchor, Color.White, 0.02f)
                surfaceContainer = ColorContrast.blend(lowAnchor, Color.White, 0.05f)
                surfaceContainerHigh = ColorContrast.blend(lowAnchor, Color.White, 0.09f)
                surfaceContainerHighest = ColorContrast.blend(highAnchor, Color.White, 0.12f)
                surfaceBright = ColorContrast.blend(highAnchor, Color.White, 0.16f)
            } else {
                surfaceContainerLow = ColorContrast.blend(lowAnchor, highAnchor, 0.12f)
                surfaceContainer = ColorContrast.blend(lowAnchor, highAnchor, 0.45f)
                surfaceContainerHigh = ColorContrast.blend(lowAnchor, highAnchor, 0.82f)
                surfaceContainerHighest = ColorContrast.blend(highAnchor, Color.White, 0.06f)
                surfaceBright = ColorContrast.blend(highAnchor, Color.White, 0.12f)
            }
        }

        val derived = LinkedHashMap<String, String>(10)
        derived["surfaceDim"] = colorToHex(surfaceDim)
        derived["surfaceBright"] = colorToHex(surfaceBright)
        derived["surfaceContainerLowest"] = colorToHex(surfaceContainerLowest)
        derived["surfaceContainerLow"] = colorToHex(surfaceContainerLow)
        derived["surfaceContainer"] = colorToHex(surfaceContainer)
        derived["surfaceContainerHigh"] = colorToHex(surfaceContainerHigh)
        derived["surfaceContainerHighest"] = colorToHex(surfaceContainerHighest)

        if (pri != null) {
            val priC = ColorContrast.blend(surf, pri, if (isLight) 0.16f else 0.22f)
            derived["priC"] = colorToHex(priC)
            val candidates = listOfNotNull(ink, ink2, Color.White, Color.Black)
            var bestInk = candidates.first()
            var bestScore = -1.0
            for (candidate in candidates) {
                val score = ColorContrast.contrastRatio(priC, candidate)
                if (score > bestScore) {
                    bestScore = score
                    bestInk = candidate
                }
            }
            derived["onpriC"] = colorToHex(bestInk)
        }

        if (ink2 != null) {
            derived["outv"] = colorToHex(ColorContrast.blend(surf, ink2, if (isLight) 0.35f else 0.32f))
        }

        return derived
    }

    /**
     * Audits raw and derived token values across all 34 WCAG AA contrast pairs
     * using [ColorContrast.contrastRatio]. Returns warnings for every pair below [minRatio].
     */
    fun auditCustomThemeContrast(
        colors: Map<String, String>?,
        fallbackColors: Map<String, String> = emptyMap(),
        minRatio: Double = CONTRAST_AA_MIN,
    ): List<ThemeContrastWarning> {
        if (colors == null) return emptyList()
        val merged = LinkedHashMap<String, String>(fallbackColors.size + colors.size)
        merged.putAll(fallbackColors)
        merged.putAll(colors)
        val derived = deriveCustomSurfaceTokens(merged)
        val warnings = mutableListOf<ThemeContrastWarning>()
        for (pair in CUSTOM_THEME_CONTRAST_PAIRS) {
            val fgHex = colors[pair.foregroundKey]
                ?: derived[pair.foregroundKey]
                ?: fallbackColors[pair.foregroundKey]
                ?: continue
            val bgHex = colors[pair.backgroundKey]
                ?: derived[pair.backgroundKey]
                ?: fallbackColors[pair.backgroundKey]
                ?: continue
            val fg = parseHexToColor(fgHex) ?: continue
            val bg = parseHexToColor(bgHex) ?: continue
            val ratio = ColorContrast.contrastRatio(fg, bg)
            if (ratio < minRatio) {
                warnings += ThemeContrastWarning(
                    labelRes = pair.labelRes,
                    foregroundKey = pair.foregroundKey,
                    backgroundKey = pair.backgroundKey,
                    ratio = ratio,
                )
            }
        }
        return warnings
    }

    /**
     * Merges active [customTheme] token overrides onto [base] and derives tonal surface
     * containers (`surfaceDim`..`surfaceBright`) plus `priC`, `onpriC`, and `outv`.
     */
    fun mergeWithPalette(
        base: PaletteDef,
        customTheme: CustomTheme?,
    ): PaletteDef {
        if (customTheme == null || !customTheme.active || customTheme.colors.isEmpty()) {
            return base
        }

        val mergedColors = LinkedHashMap<String, Long>(base.c.size + customTheme.colors.size)
        mergedColors.putAll(base.c)
        for ((key, hex) in customTheme.colors) {
            val argb = parseHexToArgbLong(hex) ?: continue
            mergedColors[key] = argb
        }

        val mergedHexColors = LinkedHashMap<String, String>(mergedColors.size)
        for ((key, argb) in mergedColors) {
            mergedHexColors[key] = argbLongToHex(argb)
        }
        val derived = deriveCustomSurfaceTokens(mergedHexColors, fallbackLight = base.light)
        derived["priC"]?.let(::parseHexToArgbLong)?.let { mergedColors["priC"] = it }
        derived["onpriC"]?.let(::parseHexToArgbLong)?.let { mergedColors["onpriC"] = it }
        derived["outv"]?.let(::parseHexToArgbLong)?.let { mergedColors["outv"] = it }

        val mergedBg = mergedColors["bg"]?.let(::Color) ?: Color(base.c.getValue("bg"))
        val mergedSurf = mergedColors["surf"]?.let(::Color) ?: mergedBg
        val mergedInk = mergedColors["ink"]?.let(::Color)
        val effectiveLight = inferLightPolarity(
            bg = mergedBg,
            surf = mergedSurf,
            ink = mergedInk,
            fallbackLight = base.light,
        )

        return PaletteDef(
            key = base.key,
            name = normalizeThemeName(customTheme.name),
            light = effectiveLight,
            note = base.note,
            c = mergedColors,
            surfaceDim = derived["surfaceDim"]?.let(::parseHexToArgbLong) ?: base.surfaceDim,
            surfaceContainerLowest = derived["surfaceContainerLowest"]?.let(::parseHexToArgbLong)
                ?: base.surfaceContainerLowest,
            surfaceContainerLow = derived["surfaceContainerLow"]?.let(::parseHexToArgbLong)
                ?: base.surfaceContainerLow,
            surfaceContainer = derived["surfaceContainer"]?.let(::parseHexToArgbLong)
                ?: base.surfaceContainer,
            surfaceContainerHigh = derived["surfaceContainerHigh"]?.let(::parseHexToArgbLong)
                ?: base.surfaceContainerHigh,
            surfaceContainerHighest = derived["surfaceContainerHighest"]?.let(::parseHexToArgbLong)
                ?: base.surfaceContainerHighest,
            surfaceBright = derived["surfaceBright"]?.let(::parseHexToArgbLong) ?: base.surfaceBright,
            effects = base.effects,
        )
    }

    /** Produces a safe filename slug for SAF JSON export. */
    fun exportFileName(theme: CustomTheme): String {
        val slug = normalizeThemeName(theme.name)
            .lowercase(Locale.US)
            .replace(Regex("[^a-z0-9]+"), "-")
            .trim('-')
            .ifEmpty { "linkpoint-theme" }
        return "$slug.linkpoint-theme.json"
    }
}
