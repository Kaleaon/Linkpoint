package app.linkpoint.viewer.theme

import androidx.compose.runtime.Immutable

/** Shadow effect block from linkpoint-design `palette-schema.v2.json`. */
@Immutable
data class ShadowEffect(
    val enabled: Boolean,
    val elevation: Float,
    val blur: Float,
    val color: Long,
)

/** Optional blur effect block from linkpoint-design `palette-schema.v2.json`. */
@Immutable
data class BlurEffect(
    val enabled: Boolean,
    val radius: Float,
)

/** Single stop inside [GradientEffect]. */
@Immutable
data class GradientStop(
    val offset: Float,
    val color: Long,
)

/** Optional gradient effect block from linkpoint-design `palette-schema.v2.json`. */
@Immutable
data class GradientEffect(
    val enabled: Boolean,
    val angle: Float,
    val stops: List<GradientStop>,
)

/** Metallic finish variants defined in linkpoint-design `palette-schema.v2.json`. */
enum class MetallicVariant {
    BRONZE,
    COPPER,
    GOLD,
    GOLD_ROYAL_BLUE,
    PLATINUM,
    ROSE_GOLD,
    SILVER,
    TITANIUM,
}

/** Four-stop metallic specular ramp. */
@Immutable
data class MetallicGradient(
    val base: Long,
    val highlight: Long,
    val shadow: Long,
    val shimmer: Long,
)

/** Optional metallic sheen effect block from linkpoint-design `palette-schema.v2.json`. */
@Immutable
data class MetallicEffect(
    val enabled: Boolean,
    val variant: MetallicVariant,
    val gradient: MetallicGradient,
    val intensity: Float,
)

/** Optional surface overlay effect block from linkpoint-design `palette-schema.v2.json`. */
@Immutable
data class OverlayEffect(
    val enabled: Boolean,
    val color: Long,
    val opacity: Float,
    val blendMode: String,
)

/** Optional shimmer animation effect block from linkpoint-design `palette-schema.v2.json`. */
@Immutable
data class ShimmerEffect(
    val enabled: Boolean,
    val speed: Float,
    val intensity: Float,
    val angle: Float,
)

/**
 * Palette-level visual effects metadata from linkpoint-design `palette-schema.v2.json`.
 * [shadows] is universal across all canonical palettes; other effect blocks are optional.
 */
@Immutable
data class PaletteEffects(
    val shadows: ShadowEffect,
    val blur: BlurEffect? = null,
    val gradients: GradientEffect? = null,
    val metallic: MetallicEffect? = null,
    val overlays: OverlayEffect? = null,
    val shimmer: ShimmerEffect? = null,
)

/**
 * Immutable colour palette definition.
 *
 * Canonical palettes are generated at build time in [CanonicalPalettes] from
 * `app/src/main/design-tokens/canonical-tokens.json` and carry explicit Material 3
 * tonal surface container tokens ([surfaceDim] through [surfaceBright]) and
 * [PaletteEffects] metadata.
 * Android-only palettes live in [AndroidExtensionPalettes] and omit explicit surface
 * tokens so [buildLinkpointColorScheme] falls back to [ColorContrast.blend].
 */
@Immutable
class PaletteDef(
    val key: String,
    val name: String,
    val light: Boolean,
    val note: String,
    val c: Map<String, Long>,
    val surfaceDim: Long? = null,
    val surfaceContainerLowest: Long? = null,
    val surfaceContainerLow: Long? = null,
    val surfaceContainer: Long? = null,
    val surfaceContainerHigh: Long? = null,
    val surfaceContainerHighest: Long? = null,
    val surfaceBright: Long? = null,
    val effects: PaletteEffects? = null,
)

object Palettes {
    /** All 64 palettes: 45 canonical palettes from linkpoint-design + 19 Android extras. */
    val ALL: List<PaletteDef> = CanonicalPalettes.ALL + AndroidExtensionPalettes.ALL

    private val byKeyMap: Map<String, PaletteDef> = ALL.associateBy { it.key }

    /** Canonical palette keys sourced from linkpoint-design. */
    val CANONICAL_KEYS: Set<String> = CanonicalPalettes.CANONICAL_KEYS

    /** Canonical key aliases (e.g. `pipboy` -> `pipboy_green`, `lcars-blue` -> `lcars_blue`). */
    val ALIASES: Map<String, String> = CanonicalPalettes.ALIASES

    fun isCanonical(key: String?): Boolean {
        val resolved = resolveKey(key) ?: return false
        return resolved in CANONICAL_KEYS
    }

    /** Resolves a palette key or canonical alias to a registered Android palette key, or null if unknown. */
    fun resolveKey(key: String?): String? {
        val raw = key?.trim()?.lowercase()?.takeIf { it.isNotBlank() } ?: return null
        val mapped = ALIASES[raw] ?: raw
        return mapped.takeIf { byKeyMap.containsKey(it) }
    }

    fun byKey(key: String?): PaletteDef {
        val resolved = resolveKey(key)
        return (if (resolved != null) byKeyMap[resolved] else null) ?: ALL.first()
    }
}
