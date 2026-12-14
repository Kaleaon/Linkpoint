package app.linkpoint.viewer.theme

import androidx.compose.runtime.Immutable

/**
 * Immutable colour palette definition.
 *
 * Canonical palettes are generated at build time in [CanonicalPalettes] from
 * `app/src/main/design-tokens/canonical-tokens.json` and carry explicit Material 3
 * tonal surface container tokens ([surfaceDim] through [surfaceBright]).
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
