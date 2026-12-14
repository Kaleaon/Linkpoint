package app.linkpoint.core.cache

import app.linkpoint.core.login.Grid
import app.linkpoint.core.login.LoginClient
import java.net.URI
import java.security.MessageDigest
import java.util.Locale

/**
 * Deterministic, collision-free, filesystem-safe per-grid cache namespace identifier.
 *
 * Every produced key strictly matches `^[a-z0-9][a-z0-9_-]{0,63}$` and contains zero path-traversal
 * or platform-unsafe characters (`/`, `\`, `..`, `:`, `?`, whitespace, control chars).
 *
 * Built-in presets (`agni`, `aditi`, `osgrid`, `kitely`, `local`) resolve to clean canonical keys
 * when their login URI matches (or is omitted). Legacy `"mock"` normalizes to `"local"`.
 * Custom grids and non-standard login URIs combine a sanitized host/key slug with a 16-hex-char
 * SHA-256 digest of the canonical normalized URI so distinct hosts, ports, paths, or schemes
 * never collide.
 */
object GridCacheKey {
    /** Namespace used before any grid is selected or when no grid identity is available. */
    const val DEFAULT: String = "default"

    private const val MAX_SLUG_LENGTH = 32
    private const val HASH_HEX_LENGTH = 16

    private val PRESET_CANONICAL_URLS: Map<String, String> = mapOf(
        Grid.AGNI.key to canonicalUriOrRaw(Grid.AGNI.loginUrl),
        Grid.ADITI.key to canonicalUriOrRaw(Grid.ADITI.loginUrl),
        Grid.OSGRID.key to canonicalUriOrRaw(Grid.OSGRID.loginUrl),
        Grid.KITELY.key to canonicalUriOrRaw(Grid.KITELY.loginUrl),
        Grid.LOCAL.key to canonicalUriOrRaw(Grid.LOCAL.loginUrl),
    )

    /** Derive the stable cache namespace key for a [Grid]. */
    fun fromGrid(grid: Grid): String = fromIdentity(gridKey = grid.key, loginUrl = grid.loginUrl)

    /**
     * Derive the stable cache namespace key from a grid key and optional login URI.
     *
     * - Blank [gridKey] and blank [loginUrl] -> [DEFAULT].
     * - Built-in preset key (`agni`, `aditi`, `osgrid`, `kitely`, `local`, or legacy `mock` -> `local`)
     *   with empty or matching canonical [loginUrl] -> the preset key itself.
     * - Any custom grid or non-standard URI -> `<slug>-<16-char sha256>` where the digest is computed
     *   over the canonical login URI (or canonicalized grid key if no URI is supplied).
     */
    fun fromIdentity(gridKey: String, loginUrl: String = ""): String {
        val rawKey = gridKey.trim().lowercase(Locale.US)
        val rawUrl = loginUrl.trim()
        if (rawKey.isEmpty() && rawUrl.isEmpty()) return DEFAULT

        val normalizedPresetKey = if (rawKey == Grid.LEGACY_MOCK_KEY) Grid.LOCAL.key else rawKey
        val canonicalUrl = if (rawUrl.isNotEmpty()) canonicalUriOrRaw(rawUrl) else ""

        // Built-in preset grids keep clean canonical directory names when loginUrl is omitted or matches.
        val expectedPresetUrl = PRESET_CANONICAL_URLS[normalizedPresetKey]
        if (expectedPresetUrl != null && (canonicalUrl.isEmpty() || canonicalUrl == expectedPresetUrl)) {
            return normalizedPresetKey
        }
        // Also match by canonical login URL alone if caller passed a preset's login URL with an empty/custom key.
        if (canonicalUrl.isNotEmpty()) {
            PRESET_CANONICAL_URLS.entries.firstOrNull { it.value == canonicalUrl }?.let { (presetKey, _) ->
                if (rawKey.isEmpty() || normalizedPresetKey == presetKey) {
                    return presetKey
                }
            }
        }

        val canonicalIdentity = if (canonicalUrl.isNotEmpty()) {
            "uri:$canonicalUrl"
        } else {
            "key:$rawKey"
        }

        val slugSource = if (canonicalUrl.isNotEmpty()) {
            val uri = runCatching { URI(canonicalUrl) }.getOrNull()
            val host = uri?.host?.lowercase(Locale.US).orEmpty()
            val port = uri?.port?.takeIf { it != -1 }
            when {
                host.isNotEmpty() && port != null -> "${host}_$port"
                host.isNotEmpty() -> host
                else -> rawKey.ifEmpty { "grid" }
            }
        } else {
            rawKey.ifEmpty { "grid" }
        }

        val slug = sanitizeSlug(slugSource).take(MAX_SLUG_LENGTH).trimEnd('-', '_').ifEmpty { "grid" }
        val hash = sha256Hex(canonicalIdentity).take(HASH_HEX_LENGTH)
        return "$slug-$hash"
    }

    /**
     * Sanitize an already-derived or externally supplied cache namespace key into a safe single
     * directory segment. If the input contains unsafe characters or path-traversal sequences, it is
     * deterministically hashed so distinct unsafe inputs never collapse onto the same directory.
     */
    fun sanitize(raw: String): String {
        val trimmed = raw.trim().lowercase(Locale.US)
        if (trimmed.isEmpty()) return DEFAULT
        if (trimmed == DEFAULT) return DEFAULT
        if (trimmed == Grid.LEGACY_MOCK_KEY) return Grid.LOCAL.key
        if (trimmed in PRESET_CANONICAL_URLS) return trimmed
        if (isStrictlySafeSegment(trimmed)) return trimmed
        return fromIdentity(gridKey = trimmed)
    }

    private fun isStrictlySafeSegment(value: String): Boolean {
        if (value.isEmpty() || value.length > 64) return false
        if (!value[0].isLetterOrDigit()) return false
        for (ch in value) {
            val ok = (ch in 'a'..'z') || (ch in '0'..'9') || ch == '-' || ch == '_'
            if (!ok) return false
        }
        return true
    }

    private fun sanitizeSlug(raw: String): String {
        val cleaned = buildString(raw.length) {
            var lastWasSep = false
            for (ch in raw.lowercase(Locale.US)) {
                if ((ch in 'a'..'z') || (ch in '0'..'9')) {
                    append(ch)
                    lastWasSep = false
                } else if (!lastWasSep && isNotEmpty()) {
                    append('_')
                    lastWasSep = true
                }
            }
        }.trim('_')
        return cleaned.ifEmpty { "grid" }
    }

    private fun canonicalUriOrRaw(rawUrl: String): String {
        val normalized = runCatching { LoginClient.normalizeLoginUri(rawUrl) }.getOrNull()
        if (normalized != null) {
            // Strip explicit default port (:80 for http, :443 for https) so equivalent URIs map identically.
            val uri = runCatching { URI(normalized) }.getOrNull()
            if (uri != null) {
                val scheme = uri.scheme?.lowercase(Locale.US).orEmpty()
                val effectivePort = when {
                    scheme == "http" && uri.port == 80 -> -1
                    scheme == "https" && uri.port == 443 -> -1
                    else -> uri.port
                }
                return runCatching {
                    URI(scheme, null, uri.host?.lowercase(Locale.US), effectivePort, uri.path, uri.query, null).toASCIIString()
                }.getOrDefault(normalized)
            }
            return normalized
        }
        return rawUrl.trim().lowercase(Locale.US)
    }

    private fun sha256Hex(input: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
        val sb = StringBuilder(digest.size * 2)
        for (b in digest) {
            val i = b.toInt() and 0xFF
            if (i < 16) sb.append('0')
            sb.append(Integer.toHexString(i))
        }
        return sb.toString()
    }
}
