package app.linkpoint.viewer.theme

import androidx.annotation.FontRes
import androidx.compose.runtime.Immutable
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import app.linkpoint.viewer.R

/**
 * Canonical typeface tokens resolved from `linkpoint-design/docs/layout-variations.json`
 * via `canonical-tokens.json` (`displayFontToken` / `bodyFontToken`).
 *
 * Eight OFL tokens map to Latin-subsetted `.ttf` binaries bundled in `res/font/`;
 * proprietary OS stacks map to the three documented Android system fallbacks.
 */
@Immutable
enum class PackFontToken(
    val familyName: String,
    val isBundledOfl: Boolean,
) {
    ANTONIO("Antonio", isBundledOfl = true),
    NUNITO_SANS("Nunito Sans", isBundledOfl = true),
    JOST("Jost", isBundledOfl = true),
    SOURCE_SERIF_4("Source Serif 4", isBundledOfl = true),
    SHARE_TECH_MONO("Share Tech Mono", isBundledOfl = true),
    JETBRAINS_MONO("JetBrains Mono", isBundledOfl = true),
    INTER("Inter", isBundledOfl = true),
    OPEN_SANS("Open Sans", isBundledOfl = true),
    SANS_SERIF("SansSerif", isBundledOfl = false),
    SERIF("Serif", isBundledOfl = false),
    MONOSPACE("Monospace", isBundledOfl = false),
}

/**
 * Central immutable registry mapping every [PackFontToken] to its Compose [FontFamily].
 *
 * Multi-weight OFL families use Latin-subsetted variable `.ttf` resources with explicit
 * `wght` axis settings matching the weights requested by [LayoutPacks.typographyFor]
 * (`Light`, `Normal`, `Medium`, `SemiBold`, `Bold`), keeping total font assets well
 * under the 1.5 MiB uncompressed budget and working completely offline.
 */
object PackFontRegistry {
    @OptIn(ExperimentalTextApi::class)
    private fun variableFontFamily(
        @FontRes resId: Int,
        weights: List<FontWeight>,
    ): FontFamily = FontFamily(
        weights.map { weight ->
            Font(
                resId = resId,
                weight = weight,
                variationSettings = FontVariation.Settings(FontVariation.weight(weight.weight)),
            )
        },
    )

    private val standardWeights: List<FontWeight> = listOf(
        FontWeight.Normal,
        FontWeight.Medium,
        FontWeight.SemiBold,
        FontWeight.Bold,
    )

    private val lightToBoldWeights: List<FontWeight> = listOf(
        FontWeight.Light,
        FontWeight.Normal,
        FontWeight.Medium,
        FontWeight.SemiBold,
        FontWeight.Bold,
    )

    val ANTONIO: FontFamily = variableFontFamily(
        resId = R.font.antonio,
        weights = listOf(
            FontWeight.Normal,
            FontWeight.SemiBold,
            FontWeight.Bold,
        ),
    )

    val NUNITO_SANS: FontFamily = variableFontFamily(
        resId = R.font.nunito_sans,
        weights = standardWeights,
    )

    val JOST: FontFamily = variableFontFamily(
        resId = R.font.jost,
        weights = standardWeights,
    )

    val SOURCE_SERIF_4: FontFamily = variableFontFamily(
        resId = R.font.source_serif_4,
        weights = standardWeights,
    )

    val SHARE_TECH_MONO: FontFamily = FontFamily(
        Font(
            resId = R.font.share_tech_mono,
            weight = FontWeight.Normal,
        ),
    )

    val JETBRAINS_MONO: FontFamily = variableFontFamily(
        resId = R.font.jetbrains_mono,
        weights = standardWeights,
    )

    val INTER: FontFamily = variableFontFamily(
        resId = R.font.inter,
        weights = lightToBoldWeights,
    )

    val OPEN_SANS: FontFamily = variableFontFamily(
        resId = R.font.open_sans,
        weights = lightToBoldWeights,
    )

    val SANS_SERIF: FontFamily = FontFamily.SansSerif
    val SERIF: FontFamily = FontFamily.Serif
    val MONOSPACE: FontFamily = FontFamily.Monospace

    fun fontFamilyFor(token: PackFontToken): FontFamily = when (token) {
        PackFontToken.ANTONIO -> ANTONIO
        PackFontToken.NUNITO_SANS -> NUNITO_SANS
        PackFontToken.JOST -> JOST
        PackFontToken.SOURCE_SERIF_4 -> SOURCE_SERIF_4
        PackFontToken.SHARE_TECH_MONO -> SHARE_TECH_MONO
        PackFontToken.JETBRAINS_MONO -> JETBRAINS_MONO
        PackFontToken.INTER -> INTER
        PackFontToken.OPEN_SANS -> OPEN_SANS
        PackFontToken.SANS_SERIF -> SANS_SERIF
        PackFontToken.SERIF -> SERIF
        PackFontToken.MONOSPACE -> MONOSPACE
    }
}
