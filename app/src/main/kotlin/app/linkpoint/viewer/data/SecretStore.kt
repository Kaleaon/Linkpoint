package app.linkpoint.viewer.data

import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import androidx.core.content.edit
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlin.io.encoding.Base64

/**
 * Credentials (the MFA hash) encrypted with an AES-GCM key held in the Android Keystore.
 * There is no plaintext fallback: if the keystore fails the secret is not kept and the user
 * is asked for a code again.
 */
class SecretStore internal constructor(
    private val sp: SharedPreferences,
    private val alias: String,
    private val keyProvider: (String) -> SecretKey,
) {
    constructor(sp: SharedPreferences, alias: String = "linkpoint_secrets") : this(
        sp = sp,
        alias = alias,
        keyProvider = ::loadOrCreateAndroidKeyStoreKey,
    )

    @Volatile
    private var cachedKey: SecretKey? = null
    private val keyLock = Any()

    fun get(key: String): String {
        val stored = sp.getString(key, null) ?: return ""
        return try {
            val blob = Base64.Default.withPadding(Base64.PaddingOption.PRESENT_OPTIONAL).decode(stored)
            val c = Cipher.getInstance(TRANSFORMATION)
            c.init(Cipher.DECRYPT_MODE, secretKey(), GCMParameterSpec(128, blob, 0, IV))
            String(c.doFinal(blob, IV, blob.size - IV), Charsets.UTF_8)
        } catch (_: Exception) {
            invalidateCachedKey()
            remove(key)
            ""
        }
    }

    fun put(key: String, value: String) {
        if (value.isEmpty()) {
            remove(key)
            return
        }
        try {
            val c = Cipher.getInstance(TRANSFORMATION)
            c.init(Cipher.ENCRYPT_MODE, secretKey())
            val blob = c.iv + c.doFinal(value.toByteArray(Charsets.UTF_8))
            sp.edit { putString(key, Base64.Default.encode(blob)) }
        } catch (_: Exception) {
            invalidateCachedKey()
            remove(key)
        }
    }

    fun contains(key: String): Boolean = sp.contains(key)

    fun remove(key: String) = sp.edit { remove(key) }

    fun removeWithPrefix(prefix: String) {
        val matchingKeys = sp.all.keys.filter { it.startsWith(prefix) }
        if (matchingKeys.isEmpty()) return
        sp.edit {
            for (storedKey in matchingKeys) {
                remove(storedKey)
            }
        }
    }

    fun countWithPrefix(prefix: String): Int = sp.all.keys.count { it.startsWith(prefix) }

    private fun secretKey(): SecretKey {
        cachedKey?.let { return it }
        return synchronized(keyLock) {
            cachedKey?.let { return@synchronized it }
            keyProvider(alias).also { cachedKey = it }
        }
    }

    private fun invalidateCachedKey() {
        synchronized(keyLock) {
            cachedKey = null
        }
    }

    private companion object {
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val IV = 12

        fun loadOrCreateAndroidKeyStoreKey(alias: String): SecretKey {
            val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            (ks.getKey(alias, null) as? SecretKey)?.let { return it }
            val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
            gen.init(
                KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .build(),
            )
            return gen.generateKey()
        }
    }
}
