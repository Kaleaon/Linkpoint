package app.linkpoint.viewer.handoff

import android.content.Intent
import android.net.Uri
import android.os.PersistableBundle
import androidx.core.net.toUri
import app.linkpoint.core.tools.SlurlDestination
import app.linkpoint.core.tools.SlurlParser
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import kotlin.io.encoding.Base64

/**
 * Non-PII session transfer state carried in Android 17 [android.app.HandoffActivityData] extras.
 *
 * Security invariant: must NEVER contain avatar names, agent UUIDs, passwords, session IDs,
 * MFA hashes, or private chat content. Only navigation state, public region coordinates, grid key,
 * and an optional single-use local-network release token are included.
 */
data class HandoffPayload(
    val version: Int = HandoffPayloadCodec.PROTOCOL_VERSION,
    val tab: String = "CHAT",
    val moreScreen: String? = null,
    val gridKey: String? = null,
    val regionName: String? = null,
    val x: Int = 128,
    val y: Int = 128,
    val z: Int = 25,
    val localServiceId: String? = null,
    val localNonce: String? = null,
) {
    val hasLocalReleaseToken: Boolean
        get() = !localServiceId.isNullOrBlank() && !localNonce.isNullOrBlank()

    fun toSlurlDestination(): SlurlDestination? {
        val cleanRegion = regionName?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return SlurlDestination(
            region = cleanRegion,
            x = x.coerceIn(SlurlParser.MIN_XY, SlurlParser.MAX_XY),
            y = y.coerceIn(SlurlParser.MIN_XY, SlurlParser.MAX_XY),
            z = z.coerceIn(SlurlParser.MIN_Z, SlurlParser.MAX_Z),
        )
    }
}

/**
 * Active handoff context held by [app.linkpoint.viewer.ViewerHost] on the receiving device
 * until login completes or the user dismisses it.
 */
data class PendingHandoffSession(
    val tab: String,
    val moreScreen: String? = null,
    val gridKey: String? = null,
    val regionName: String? = null,
    val localServiceId: String? = null,
    val localNonce: String? = null,
    val guidedFallbackActive: Boolean = false,
) {
    val hasLocalReleaseToken: Boolean
        get() = !localServiceId.isNullOrBlank() && !localNonce.isNullOrBlank()
}

/**
 * Cryptographic helpers for single-use local-network handoff release tokens.
 */
object HandoffNonceUtil {
    private const val SERVICE_ID_RANDOM_BYTES = 4
    private const val NONCE_RANDOM_BYTES = 32
    private val secureRandom = SecureRandom()

    fun generateServiceId(): String {
        val bytes = ByteArray(SERVICE_ID_RANDOM_BYTES)
        secureRandom.nextBytes(bytes)
        val hex = bytes.joinToString(separator = "") { "%02x".format(it) }
        return "lp-ho-$hex"
    }

    fun generateNonce(): String {
        val bytes = ByteArray(NONCE_RANDOM_BYTES)
        secureRandom.nextBytes(bytes)
        return Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT).encode(bytes)
    }

    fun constantTimeEquals(expected: String, actual: String): Boolean {
        if (expected.isEmpty() || actual.isEmpty()) return false
        return MessageDigest.isEqual(
            expected.toByteArray(Charsets.UTF_8),
            actual.toByteArray(Charsets.UTF_8),
        )
    }
}

/**
 * Encodes and decodes [HandoffPayload] values to/from strict non-PII maps, [PersistableBundle],
 * and [Intent] extras while enforcing a hard 4KB serialized size ceiling (well below Android 17's
 * 50KB HandoffActivityData cap).
 */
object HandoffPayloadCodec {
    const val PROTOCOL_VERSION = 1

    /** Hard ceiling for serialized handoff extras (4KB, well under Android 17's 50KB limit). */
    const val MAX_PAYLOAD_BYTES = 4096

    const val KEY_VERSION = "app.linkpoint.handoff.version"
    const val KEY_TAB = "app.linkpoint.handoff.tab"
    const val KEY_MORE_SCREEN = "app.linkpoint.handoff.more_screen"
    const val KEY_GRID_KEY = "app.linkpoint.handoff.grid_key"
    const val KEY_REGION = "app.linkpoint.handoff.region"
    const val KEY_X = "app.linkpoint.handoff.x"
    const val KEY_Y = "app.linkpoint.handoff.y"
    const val KEY_Z = "app.linkpoint.handoff.z"
    const val KEY_LOCAL_SERVICE_ID = "app.linkpoint.handoff.local_service_id"
    const val KEY_LOCAL_NONCE = "app.linkpoint.handoff.local_nonce"

    val ALLOWED_KEYS: Set<String> = setOf(
        KEY_VERSION,
        KEY_TAB,
        KEY_MORE_SCREEN,
        KEY_GRID_KEY,
        KEY_REGION,
        KEY_X,
        KEY_Y,
        KEY_Z,
        KEY_LOCAL_SERVICE_ID,
        KEY_LOCAL_NONCE,
    )

    private const val MAX_TAB_CHARS = 32
    private const val MAX_MORE_SCREEN_CHARS = 48
    private const val MAX_GRID_KEY_CHARS = 64
    private const val MAX_REGION_CHARS = 128
    private const val MAX_SERVICE_ID_CHARS = 32
    private const val MAX_NONCE_CHARS = 128

    fun encodeToMap(payload: HandoffPayload): Map<String, String> {
        val cleanTab = sanitizeToken(payload.tab, MAX_TAB_CHARS)?.uppercase() ?: "CHAT"
        val cleanMore = sanitizeToken(payload.moreScreen, MAX_MORE_SCREEN_CHARS)?.uppercase()
        val cleanGrid = sanitizeFreeText(payload.gridKey, MAX_GRID_KEY_CHARS)
        val cleanRegion = sanitizeFreeText(payload.regionName, MAX_REGION_CHARS)
        val cleanServiceId = sanitizeToken(payload.localServiceId, MAX_SERVICE_ID_CHARS)
        val cleanNonce = sanitizeToken(payload.localNonce, MAX_NONCE_CHARS)

        val out = LinkedHashMap<String, String>()
        out[KEY_VERSION] = PROTOCOL_VERSION.toString()
        out[KEY_TAB] = cleanTab
        if (cleanMore != null) out[KEY_MORE_SCREEN] = cleanMore
        if (cleanGrid != null) out[KEY_GRID_KEY] = cleanGrid
        if (cleanRegion != null) {
            out[KEY_REGION] = cleanRegion
            out[KEY_X] = payload.x.coerceIn(SlurlParser.MIN_XY, SlurlParser.MAX_XY).toString()
            out[KEY_Y] = payload.y.coerceIn(SlurlParser.MIN_XY, SlurlParser.MAX_XY).toString()
            out[KEY_Z] = payload.z.coerceIn(SlurlParser.MIN_Z, SlurlParser.MAX_Z).toString()
        }
        if (cleanServiceId != null && cleanNonce != null) {
            out[KEY_LOCAL_SERVICE_ID] = cleanServiceId
            out[KEY_LOCAL_NONCE] = cleanNonce
        }
        check(serializedByteSize(out) < MAX_PAYLOAD_BYTES) {
            "Serialized handoff payload exceeded $MAX_PAYLOAD_BYTES bytes"
        }
        return out
    }

    fun decodeFromMap(map: Map<String, String?>): HandoffPayload? {
        val version = map[KEY_VERSION]?.trim()?.toIntOrNull() ?: return null
        if (version != PROTOCOL_VERSION) return null
        val tab = sanitizeToken(map[KEY_TAB], MAX_TAB_CHARS)?.uppercase() ?: "CHAT"
        val moreScreen = sanitizeToken(map[KEY_MORE_SCREEN], MAX_MORE_SCREEN_CHARS)?.uppercase()
        val gridKey = sanitizeFreeText(map[KEY_GRID_KEY], MAX_GRID_KEY_CHARS)
        val regionName = sanitizeFreeText(map[KEY_REGION], MAX_REGION_CHARS)
        val x = map[KEY_X]?.trim()?.toIntOrNull()?.coerceIn(SlurlParser.MIN_XY, SlurlParser.MAX_XY) ?: 128
        val y = map[KEY_Y]?.trim()?.toIntOrNull()?.coerceIn(SlurlParser.MIN_XY, SlurlParser.MAX_XY) ?: 128
        val z = map[KEY_Z]?.trim()?.toIntOrNull()?.coerceIn(SlurlParser.MIN_Z, SlurlParser.MAX_Z) ?: 25
        val serviceId = sanitizeToken(map[KEY_LOCAL_SERVICE_ID], MAX_SERVICE_ID_CHARS)
        val nonce = sanitizeToken(map[KEY_LOCAL_NONCE], MAX_NONCE_CHARS)
        val pairedServiceId = if (serviceId != null && nonce != null) serviceId else null
        val pairedNonce = if (serviceId != null && nonce != null) nonce else null
        return HandoffPayload(
            version = version,
            tab = tab,
            moreScreen = moreScreen,
            gridKey = gridKey,
            regionName = regionName,
            x = x,
            y = y,
            z = z,
            localServiceId = pairedServiceId,
            localNonce = pairedNonce,
        )
    }

    fun serializedByteSize(encoded: Map<String, String>): Int {
        var total = 0
        for ((key, value) in encoded) {
            total += key.toByteArray(Charsets.UTF_8).size
            total += value.toByteArray(Charsets.UTF_8).size
            total += 2
        }
        return total
    }

    fun toPersistableBundle(payload: HandoffPayload): PersistableBundle {
        val encoded = encodeToMap(payload)
        return PersistableBundle(encoded.size).apply {
            for ((key, value) in encoded) {
                putString(key, value)
            }
        }
    }

    fun parseFromIntent(intent: Intent?): HandoffPayload? {
        if (intent == null) return null
        val rawVersion = intent.getStringExtra(KEY_VERSION) ?: return null
        val map = LinkedHashMap<String, String?>(ALLOWED_KEYS.size)
        map[KEY_VERSION] = rawVersion
        for (key in ALLOWED_KEYS) {
            if (key == KEY_VERSION) continue
            map[key] = intent.getStringExtra(key)
        }
        return decodeFromMap(map)
    }

    fun clearFromIntent(intent: Intent?) {
        if (intent == null) return
        for (key in ALLOWED_KEYS) {
            intent.removeExtra(key)
        }
    }

    /**
     * Formats the canonical `https://maps.secondlife.com/secondlife/<Region>/<x>/<y>/<z>`
     * fallback URI used when handing off to a desktop browser or device without Linkpoint.
     */
    fun buildWebFallbackUrl(payload: HandoffPayload): String? {
        val cleanRegion = sanitizeFreeText(payload.regionName, MAX_REGION_CHARS) ?: return null
        val encodedRegion = URLEncoder.encode(cleanRegion, Charsets.UTF_8.name()).replace("+", "%20")
        val cx = payload.x.coerceIn(SlurlParser.MIN_XY, SlurlParser.MAX_XY)
        val cy = payload.y.coerceIn(SlurlParser.MIN_XY, SlurlParser.MAX_XY)
        val cz = payload.z.coerceIn(SlurlParser.MIN_Z, SlurlParser.MAX_Z)
        return "https://maps.secondlife.com/secondlife/$encodedRegion/$cx/$cy/$cz"
    }

    fun buildWebFallbackUri(payload: HandoffPayload): Uri? {
        val url = buildWebFallbackUrl(payload) ?: return null
        return runCatching { url.toUri() }.getOrNull()
    }

    private fun sanitizeToken(raw: String?, maxLen: Int): String? {
        val trimmed = raw?.trim()?.take(maxLen) ?: return null
        if (trimmed.isEmpty()) return null
        if (trimmed.any { ch -> ch.code < 0x21 || ch.code > 0x7E }) return null
        return trimmed
    }

    private fun sanitizeFreeText(raw: String?, maxLen: Int): String? {
        val trimmed = raw?.trim()?.take(maxLen) ?: return null
        if (trimmed.isEmpty()) return null
        if (trimmed.any { ch -> ch.code < 0x20 || ch == '\u007F' }) return null
        return trimmed
    }
}
