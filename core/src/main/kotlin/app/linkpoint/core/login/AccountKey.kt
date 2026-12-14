package app.linkpoint.core.login

import java.security.MessageDigest

/**
 * Storage key for one account on one grid. "First Last", "first.last" and "first_last" name the same
 * account, and a bare name is a "Resident" account, so they all share a key. Hashed so the account
 * list is not readable from the preferences file.
 */
object AccountKey {
    fun of(gridKey: String, loginName: String): String {
        val cleanGrid = gridKey.trim().lowercase().replace('\r', ' ').replace('\n', ' ')
        var name = loginName.trim().lowercase().replace('.', ' ').replace('_', ' ').replace(Regex("\\s+"), " ")
        if (!name.contains(' ')) name += " resident"
        val digest = MessageDigest.getInstance("SHA-256").digest("$cleanGrid\n$name".toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    /**
     * SharedPreferences key for an account's MFA device hash. Built-in presets keep their legacy
     * `mfa:<sha256>` key, while custom grids are namespaced under `mfa:<gridKey>:<sha256>` so
     * custom grid keys never collide and can be purged cleanly on grid deletion.
     */
    fun mfaStorageKey(gridKey: String, loginName: String): String {
        val cleanGrid = gridKey.trim().lowercase()
        val accountHash = of(cleanGrid, loginName)
        return if (cleanGrid in Grid.PRESET_KEYS) {
            "mfa:$accountHash"
        } else {
            "${mfaCustomPrefix(cleanGrid)}$accountHash"
        }
    }

    fun mfaCustomPrefix(gridKey: String): String {
        val safeScope = sanitizeGridScope(gridKey)
        return "mfa:$safeScope:"
    }

    const val PASSWORD_KEY_PREFIX = "pwd:"

    /**
     * SharedPreferences key for an account's Android Keystore AES-GCM encrypted password.
     * Built-in presets use `pwd:<sha256>`, while custom grids are namespaced under
     * `pwd:<gridKey>:<sha256>` so custom grid deletion purges associated credentials cleanly.
     */
    fun passwordStorageKey(gridKey: String, loginName: String): String {
        val cleanGrid = gridKey.trim().lowercase()
        val accountHash = of(cleanGrid, loginName)
        return if (cleanGrid in Grid.PRESET_KEYS) {
            "$PASSWORD_KEY_PREFIX$accountHash"
        } else {
            "${passwordCustomPrefix(cleanGrid)}$accountHash"
        }
    }

    fun passwordCustomPrefix(gridKey: String): String =
        "$PASSWORD_KEY_PREFIX${sanitizeGridScope(gridKey)}:"

    private fun sanitizeGridScope(gridKey: String): String =
        gridKey.trim().lowercase()
            .replace(Regex("[^a-z0-9._-]+"), "-")
            .trim('-')
            .ifEmpty { "custom" }
}
