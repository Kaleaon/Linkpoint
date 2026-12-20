package app.linkpoint.viewer.data

import androidx.core.content.edit
import app.linkpoint.core.tools.LovenseConfig
import java.util.UUID

// Lovense Standard API local bridge preferences (strictly opt-in, OFF by default).
// All preference keys are backed by PrefsKeyRegistry.

internal fun Prefs.readLovenseEnabled(): Boolean = sp.getBoolean("lovense_enabled", false)

internal fun Prefs.writeLovenseEnabled(value: Boolean) {
    sp.edit { putBoolean("lovense_enabled", value) }
}

internal fun Prefs.readLovenseHost(): String = sp.getString("lovense_host", LovenseConfig.DEFAULT_HOST)
    ?.trim()
    ?.ifBlank { LovenseConfig.DEFAULT_HOST }
    ?: LovenseConfig.DEFAULT_HOST

internal fun Prefs.writeLovenseHost(value: String) {
    sp.edit {
        putString("lovense_host", value.trim().ifBlank { LovenseConfig.DEFAULT_HOST })
    }
}

internal fun Prefs.readLovenseHttpPort(): Int = sp.getInt("lovense_http_port", LovenseConfig.DEFAULT_HTTP_PORT).coerceIn(1, 65535)

internal fun Prefs.writeLovenseHttpPort(value: Int) {
    sp.edit { putInt("lovense_http_port", value.coerceIn(1, 65535)) }
}

internal fun Prefs.readLovenseHttpsPort(): Int = sp.getInt("lovense_https_port", LovenseConfig.DEFAULT_HTTPS_PORT).coerceIn(1, 65535)

internal fun Prefs.writeLovenseHttpsPort(value: Int) {
    sp.edit { putInt("lovense_https_port", value.coerceIn(1, 65535)) }
}

internal fun Prefs.readLovenseUseHttps(): Boolean = sp.getBoolean("lovense_use_https", false)

internal fun Prefs.writeLovenseUseHttps(value: Boolean) {
    sp.edit { putBoolean("lovense_use_https", value) }
}

internal fun Prefs.readLovenseIntensityCap(): Int = sp.getInt("lovense_intensity_cap", LovenseConfig.DEFAULT_INTENSITY_CAP)
    .coerceIn(LovenseConfig.MIN_INTENSITY_CAP, LovenseConfig.MAX_INTENSITY_CAP)

internal fun Prefs.writeLovenseIntensityCap(value: Int) {
    sp.edit {
        putInt(
            "lovense_intensity_cap",
            value.coerceIn(LovenseConfig.MIN_INTENSITY_CAP, LovenseConfig.MAX_INTENSITY_CAP),
        )
    }
}

internal fun Prefs.readLovenseTrustedOwners(gridScope: String = activeGridCacheKey): Set<UUID> {
    val scope = resolveGridScope(gridScope)
    val canonicalKey = "${Prefs.KEY_LOVENSE_TRUSTED_OWNERS_V2_PREFIX}$scope"
    if (sp.contains(canonicalKey)) {
        return decodeLovenseTrustedOwners(sp.getString(canonicalKey, null))
    }
    if (sp.contains(Prefs.KEY_LOVENSE_TRUSTED_OWNERS_LEGACY)) {
        val decoded = decodeLovenseTrustedOwners(sp.getString(Prefs.KEY_LOVENSE_TRUSTED_OWNERS_LEGACY, null))
        sp.edit {
            if (decoded.isNotEmpty()) {
                putString(canonicalKey, encodeLovenseTrustedOwners(decoded))
            }
            remove(Prefs.KEY_LOVENSE_TRUSTED_OWNERS_LEGACY)
        }
        return decoded
    }
    return emptySet()
}

internal fun Prefs.writeLovenseTrustedOwners(
    owners: Set<UUID>,
    gridScope: String = activeGridCacheKey,
) {
    val scope = resolveGridScope(gridScope)
    val canonicalKey = "${Prefs.KEY_LOVENSE_TRUSTED_OWNERS_V2_PREFIX}$scope"
    val encoded = encodeLovenseTrustedOwners(owners)
    sp.edit {
        putString(canonicalKey, encoded)
        if (sp.contains(Prefs.KEY_LOVENSE_TRUSTED_OWNERS_LEGACY)) {
            remove(Prefs.KEY_LOVENSE_TRUSTED_OWNERS_LEGACY)
        }
    }
}

private fun decodeLovenseTrustedOwners(raw: String?): Set<UUID> {
    val text = raw.orEmpty()
    if (text.isBlank()) return emptySet()
    return text.split(',')
        .mapNotNull { token -> runCatching { UUID.fromString(token.trim()) }.getOrNull() }
        .toSet()
}

private fun encodeLovenseTrustedOwners(owners: Set<UUID>): String = owners
    .map { it.toString() }
    .sorted()
    .joinToString(",")

internal fun Prefs.readLovenseConfig(gridScope: String = activeGridCacheKey): LovenseConfig = LovenseConfig(
    enabled = lovenseEnabled,
    host = lovenseHost,
    httpPort = lovenseHttpPort,
    httpsPort = lovenseHttpsPort,
    useHttps = lovenseUseHttps,
    intensityCap = lovenseIntensityCap,
    trustedOwners = loadLovenseTrustedOwners(gridScope),
).normalized()
