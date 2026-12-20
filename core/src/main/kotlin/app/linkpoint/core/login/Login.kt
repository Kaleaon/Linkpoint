package app.linkpoint.core.login

import app.linkpoint.core.ViewerIdentity
import app.linkpoint.core.audio.StreamUrlResolver
import app.linkpoint.core.model.InventoryFolder
import app.linkpoint.core.model.MaturityRating
import app.linkpoint.core.net.EndpointBlockedException
import app.linkpoint.core.net.EndpointPolicy
import app.linkpoint.core.net.Http
import app.linkpoint.core.net.HttpResponseTooLargeException
import app.linkpoint.core.net.ReconnectAttemptResult
import app.linkpoint.core.util.XmlSupport
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.net.InetAddress
import java.net.URI
import java.net.UnknownHostException
import java.security.MessageDigest

/** Parsed fields returned by an OpenSim `/get_grid_info` XML endpoint. */
data class ProbedGridInfo(
    val gridNick: String = "",
    val gridName: String = "",
    val loginUrl: String = "",
    val splashUrl: String = "",
    val destinationsUrl: String = "",
    val registerUrl: String = "",
    val passwordUrl: String = "",
    val helpUrl: String = "",
)

/**
 * What kind of destination a picker entry is. LINDEN_GRID entries log in to
 * an SL/OpenSim grid; LINKPOINT_WORLD entries enter a manifold world
 * (Track B) with no login server, password, splash or ToS. Federated
 * identity/cache for worlds stays segregated from SL credentials/cache.
 */
@Serializable
enum class DestinationKind { LINDEN_GRID, LINKPOINT_WORLD }

/** A grid a resident can log in to, including its official splash, destinations, and info endpoints. */
@Serializable
data class Grid(
    val key: String,
    val label: String,
    val loginUrl: String,
    val splashUrl: String = "",
    val destinationsUrl: String = "",
    val gridInfoUrl: String = "",
    val statusApiUrl: String = "",
    /** Where this grid's Terms of Service can be read, shown on the login screen before acceptance. */
    val termsUrl: String = "",
    /** HTTPS web portal URL for purchasing grid currency (L$), or empty when unsupported. */
    val buyCurrencyUrl: String = "",
    /** HTTPS web portal URL for viewing account L$ transaction history, or empty when unsupported. */
    val transactionHistoryUrl: String = "",
    /** HTTP(S) URL for creating a new account on this grid, or empty when unpublished. */
    val registerUrl: String = "",
    /** HTTP(S) URL for resetting a forgotten password on this grid, or empty when unpublished. */
    val passwordUrl: String = "",
    /** HTTP(S) URL for login support or help documentation on this grid, or empty when unpublished. */
    val helpUrl: String = "",
    /** Destination discriminator; defaults keep every stored custom grid decoding as a Linden grid. */
    val kind: DestinationKind = DestinationKind.LINDEN_GRID,
    /** Worlds only: saved join ticket (host key + world metadata); empty for Linden grids and local worlds. */
    val worldTicket: String = "",
    /** Worlds only: deterministic generation seed for a local/offline world. */
    val worldSeed: Long = 0L,
) {
    val isCustom: Boolean get() = key !in PRESET_KEYS

    companion object {
        private const val MAX_CUSTOM_GRIDS = 100
        private const val MAX_WORLD_TICKET_LENGTH = 4096
        private const val MAX_LABEL_LENGTH = 120
        private val customJson = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }

        val AGNI = Grid(
            key = "agni",
            label = "Second Life (Main Grid - Agni)",
            loginUrl = "https://login.agni.lindenlab.com/cgi-bin/login.cgi",
            splashUrl = "https://viewer-splash.secondlife.com/",
            destinationsUrl = "https://secondlife.com/destinations",
            statusApiUrl = "https://status.secondlifegrid.net/api/v2/summary.json",
            termsUrl = "https://lindenlab.com/legal/second-life-terms-and-conditions",
            buyCurrencyUrl = "https://secondlife.com/my/lindex/buy.php",
            transactionHistoryUrl = "https://secondlife.com/my/account/transactions.php",
            registerUrl = "https://join.secondlife.com/",
            passwordUrl = "https://secondlife.com/my/account/request.php",
            helpUrl = "https://secondlife.com/support",
        )
        val ADITI = Grid(
            key = "aditi",
            label = "Second Life Beta (Aditi)",
            loginUrl = "https://login.aditi.lindenlab.com/cgi-bin/login.cgi",
            splashUrl = "https://viewer-splash.secondlife.com/",
            destinationsUrl = "https://secondlife.com/destinations",
            statusApiUrl = "https://status.secondlifegrid.net/api/v2/summary.json",
            termsUrl = "https://lindenlab.com/legal/second-life-terms-and-conditions",
            buyCurrencyUrl = "https://secondlife.com/my/lindex/buy.php",
            transactionHistoryUrl = "https://secondlife.com/my/account/transactions.php",
            registerUrl = "https://join.secondlife.com/",
            passwordUrl = "https://secondlife.com/my/account/request.php",
            helpUrl = "https://secondlife.com/support",
        )
        val OSGRID = Grid(
            key = "osgrid",
            label = "OSgrid (OpenSim)",
            loginUrl = "https://login.osgrid.org/",
            splashUrl = "https://www.osgrid.org/index.php/welcome",
            destinationsUrl = "https://www.osgrid.org/index.php/destinations",
            gridInfoUrl = "https://login.osgrid.org/get_grid_info",
        )
        val KITELY = Grid(
            key = "kitely",
            label = "Kitely (OpenSim)",
            loginUrl = "https://login.kitely.com/",
            splashUrl = "https://www.kitely.com/virtual-world-news",
            destinationsUrl = "https://www.kitely.com/search",
            gridInfoUrl = "https://login.kitely.com/get_grid_info",
        )
        val LOCAL = Grid(
            key = "local",
            label = "On-device Local Region",
            loginUrl = "http://127.0.0.1:${app.linkpoint.core.sim.LocalGridServer.DEFAULT_HTTP_PORT}/login",
        )

        /** Offline manifold planet (Track B0): no account, no password, seed-generated. */
        val MY_WORLD = Grid(
            key = "world:my-world",
            label = "My World (offline planet)",
            loginUrl = "",
            kind = DestinationKind.LINKPOINT_WORLD,
            worldSeed = 42L,
        )
        const val LEGACY_MOCK_KEY = "mock"
        val ALL = listOf(AGNI, ADITI, OSGRID, KITELY, LOCAL, MY_WORLD)
        val PRESET_KEYS = setOf(AGNI.key, ADITI.key, OSGRID.key, KITELY.key, LOCAL.key, MY_WORLD.key, LEGACY_MOCK_KEY)

        fun byKey(key: String, customGrids: Iterable<Grid> = emptyList()): Grid {
            if (key == LEGACY_MOCK_KEY) return LOCAL
            return ALL.firstOrNull { it.key == key }
                ?: customGrids.firstOrNull { it.key == key }
                ?: AGNI
        }

        fun encodeCustomList(grids: Collection<Grid>): String = customJson.encodeToString(ListSerializer(serializer()), grids.filter { it.isCustom })

        /** Stored data is untrusted: validate schemes, keys, and lengths before exposing saved custom grids. */
        fun decodeCustomList(raw: String?): List<Grid> {
            if (raw.isNullOrBlank()) return emptyList()
            val parsed = try {
                customJson.decodeFromString(ListSerializer(serializer()), raw)
            } catch (_: Exception) {
                return emptyList()
            }
            val seenKeys = HashSet<String>()
            val seenUrls = HashSet<String>()
            return parsed.mapNotNull { g ->
                val cleanKey = g.key.trim().lowercase()
                if (cleanKey.isEmpty() || cleanKey in PRESET_KEYS) return@mapNotNull null
                if (g.kind == DestinationKind.LINKPOINT_WORLD) {
                    // World entries carry a ticket/seed, not a login URI:
                    // validate shape instead of normalizeLoginUri, which
                    // would reject them. Keys are namespaced world:...
                    if (!cleanKey.startsWith("world:")) return@mapNotNull null
                    if (g.worldTicket.length > MAX_WORLD_TICKET_LENGTH) return@mapNotNull null
                    if (!seenKeys.add(cleanKey)) return@mapNotNull null
                    return@mapNotNull Grid(
                        key = cleanKey,
                        label = g.label.trim().ifEmpty { "World" }.take(MAX_LABEL_LENGTH),
                        loginUrl = "",
                        kind = DestinationKind.LINKPOINT_WORLD,
                        worldTicket = g.worldTicket.trim(),
                        worldSeed = g.worldSeed,
                    )
                }
                val normalizedLogin = runCatching { LoginClient.normalizeLoginUri(g.loginUrl) }.getOrNull() ?: return@mapNotNull null
                if (!seenKeys.add(cleanKey) || !seenUrls.add(normalizedLogin)) return@mapNotNull null
                val label = g.label.trim().ifEmpty { LoginClient.defaultGridLabel(normalizedLogin) }.take(MAX_LABEL_LENGTH)
                Grid(
                    key = cleanKey,
                    label = label,
                    loginUrl = normalizedLogin,
                    splashUrl = LoginClient.sanitizeOptionalHttpUrl(g.splashUrl),
                    destinationsUrl = LoginClient.sanitizeOptionalHttpUrl(g.destinationsUrl),
                    gridInfoUrl = LoginClient.sanitizeOptionalHttpUrl(g.gridInfoUrl),
                    statusApiUrl = LoginClient.sanitizeOptionalHttpUrl(g.statusApiUrl),
                    termsUrl = LoginClient.sanitizeOptionalHttpUrl(g.termsUrl),
                    buyCurrencyUrl = LoginClient.sanitizeOptionalHttpsUrl(g.buyCurrencyUrl),
                    transactionHistoryUrl = LoginClient.sanitizeOptionalHttpsUrl(g.transactionHistoryUrl),
                    registerUrl = LoginClient.sanitizeOptionalHttpUrl(g.registerUrl),
                    passwordUrl = LoginClient.sanitizeOptionalHttpUrl(g.passwordUrl),
                    helpUrl = LoginClient.sanitizeOptionalHttpUrl(g.helpUrl),
                )
            }.take(MAX_CUSTOM_GRIDS)
        }
    }
}

/**
 * Pure-JVM typed reason for login failures, input validation errors, redirect violations,
 * and login transport limits. Mapped exhaustively to localized Android string resources in `:app`.
 */
sealed interface LoginFailureReason {
    // Grid refusals
    data class MfaChallenge(val gridDetail: String? = null) : LoginFailureReason
    data object BadCredentials : LoginFailureReason
    data object AlreadyLoggedIn : LoginFailureReason
    data object TermsOfServiceRequired : LoginFailureReason
    data class TermsOfServiceNotAccepted(val gridLabel: String) : LoginFailureReason
    data object UpdateRequired : LoginFailureReason
    data class CriticalMessage(val gridMessage: String? = null) : LoginFailureReason
    data object AccountDisabled : LoginFailureReason
    data class MfaFailed(val gridDetail: String? = null) : LoginFailureReason
    data class XmlRpcFault(val detail: String) : LoginFailureReason
    data object TooManyRedirects : LoginFailureReason
    data class GridRefused(val gridMessage: String? = null) : LoginFailureReason

    // Client-side input validation
    data object MissingAvatarName : LoginFailureReason
    data object InvalidAvatarNameCharacters : LoginFailureReason
    data object InvalidStartLocation : LoginFailureReason
    data object MissingPassword : LoginFailureReason
    data object InvalidInput : LoginFailureReason

    // Login redirect security violations
    data object RedirectInvalidInitialUrl : LoginFailureReason
    data object RedirectInvalidTarget : LoginFailureReason
    data object RedirectHttpsDowngrade : LoginFailureReason
    data class RedirectCrossDomain(val targetHost: String) : LoginFailureReason
    data class RedirectDisallowedTarget(val targetHost: String, val detail: String? = null) : LoginFailureReason

    // Transport and protocol limits
    data class ResponseTooLarge(val maxBytes: Int) : LoginFailureReason
    data class HttpStatus(val statusCode: Int) : LoginFailureReason
    data class Timeout(val timeoutSeconds: Long) : LoginFailureReason
    data class ConnectionError(val detail: String) : LoginFailureReason
    data class LocalGridFailed(val detail: String) : LoginFailureReason
}

/** Input validation exception carrying a typed [LoginFailureReason] while preserving [IllegalArgumentException]. */
class LoginValidationException(
    val typedReason: LoginFailureReason,
    override val message: String,
    cause: Throwable? = null,
) : IllegalArgumentException(message, cause) {
    /** Raw English diagnostic message for logs and bug reports. */
    val debugMessage: String get() = message
}

/** Transport-level login exception carrying a typed [LoginFailureReason] while preserving [java.io.IOException]. */
class LoginTransportException(
    val typedReason: LoginFailureReason,
    override val message: String,
    cause: Throwable? = null,
) : java.io.IOException(message, cause) {
    /** Raw English diagnostic message for logs and bug reports. */
    val debugMessage: String get() = message
}

/** What a grid refused a login for. The UI uses [code], [mfaRequired], and [typedReason] to respond. */
class LoginFailure(
    val reason: String,
    val code: String,
    val mfaRequired: Boolean,
    override val message: String,
    val gridMessage: String? = null,
    val typedReason: LoginFailureReason = LoginFailureReason.GridRefused(gridMessage),
) : Exception(message) {
    /** Raw English diagnostic message preserved for telemetry logs and bug reports. */
    val debugMessage: String get() = message
}

data class LoginRequest(
    val grid: Grid,
    /** "First Last", "first.last" or a single name (last name becomes "Resident"). */
    val username: String,
    val password: String,
    val start: String = "last",
    val mfaToken: String = "",
    val mfaHash: String = "",
    /** A random id kept on this install; hashed into the id0 / mac fields, never sent raw. */
    val deviceId: String,
    val platformVersion: String = "Android",
    /**
     * The actual build version of the running shell (Android: `BuildConfig.VERSION_NAME`,
     * CI-stamped `2.((run-102)/1000).((run-102)%1000)`; see ViewerIdentity). Sent as the login `version` so the grid sees the real build,
     * not a source constant. Defaults to [ViewerIdentity.VERSION] as a fallback.
     */
    val viewerVersion: String = ViewerIdentity.VERSION,
    /**
     * True only when the user has actually been shown this grid's Terms of Service in the
     * shell and explicitly accepted them. Login asserts `agree_to_tos` from this flag and
     * nothing else — it is never hardcoded.
     */
    val tosAccepted: Boolean = false,
    /**
     * True only after the grid's critical message has actually been displayed to the user
     * (a `critical` login refusal surfaces it; the next attempt may then assert this).
     */
    val criticalRead: Boolean = false,
)

data class Buddy(val id: String, val rightsGiven: Int, val rightsHas: Int)

data class LoginResult(
    val agentId: String,
    val sessionId: String,
    val secureSessionId: String,
    val circuitCode: Int,
    val simIp: String,
    val simPort: Int,
    val seedCapability: String,
    val firstName: String,
    val lastName: String,
    val regionX: Int,
    val regionY: Int,
    val message: String,
    val buddies: List<Buddy>,
    val inventoryRootId: String?,
    val inventorySkeleton: List<InventoryFolder> = emptyList(),
    val libraryRootId: String? = null,
    val libraryOwnerId: String? = null,
    val librarySkeleton: List<InventoryFolder> = emptyList(),
    /** Active gesture (itemId to assetId) pairs sent by the grid at login. */
    val activeGestures: List<Pair<java.util.UUID, java.util.UUID>> = emptyList(),
    /** Returned after an MFA login so this device is not challenged again. */
    val mfaHash: String?,
    /** HTTP base URL for world map tiles advertised by the grid at login (`map-server-url`), or null when none. */
    val mapServerUrl: String? = null,
    /** Active account maturity rating reported by the grid at login (`agent_access`), or null when omitted. */
    val agentAccess: MaturityRating? = null,
    /** Maximum account maturity rating permitted for this account (`agent_access_max`), or null when omitted. */
    val agentAccessMax: MaturityRating? = null,
    val raw: Map<String, Any?>,
) {
    val fullName: String get() = "$firstName $lastName"
}

/**
 * Pure-JVM classifier mapping grid login failure codes to auto-reconnect retry decisions.
 *
 * Permanent refusal codes (invalid credentials, ToS, required viewer update, grid critical message,
 * disabled account, or MFA challenges/failures) abort background retries immediately, whereas
 * `already_logged_in` and transient transport errors remain retryable.
 */
object LoginRetryClassifier {
    val PERMANENT_FAILURE_CODES: Set<String> = setOf(
        "bad_credentials",
        "terms",
        "update_required",
        "critical_message",
        "account_disabled",
        "mfa_required",
        "mfa_failed",
    )

    fun classify(code: String?): ReconnectAttemptResult {
        val normalized = code?.trim()?.lowercase()
        return if (normalized != null && normalized in PERMANENT_FAILURE_CODES) {
            ReconnectAttemptResult.ABORT
        } else {
            ReconnectAttemptResult.RETRY
        }
    }

    fun isPermanentFailure(code: String?): Boolean = classify(code) == ReconnectAttemptResult.ABORT
}

object LoginClient {
    private val REASONS = mapOf(
        "mfa_challenge" to ("mfa_required" to "This account uses multi-factor authentication. Enter the code from your authenticator app."),
        "key" to ("bad_credentials" to "The name or password is incorrect."),
        "presence" to ("already_logged_in" to "This account is already logged in. Wait a minute and try again, or log out of the other session."),
        "tos" to ("terms" to "The grid requires you to accept its Terms of Service before logging in."),
        "update" to ("update_required" to "The grid requires a newer viewer version."),
        "critical" to ("critical_message" to "The grid has a critical message that must be read before logging in:"),
        "disabled" to ("account_disabled" to "This account has been disabled."),
        "mfa_failure" to ("mfa_failed" to "The multi-factor code was not accepted. Try the next code."),
    )

    private val OPTIONS = listOf(
        "inventory-root", "inventory-skeleton", "inventory-lib-root", "inventory-lib-owner", "inventory-skel-lib",
        "gestures", "display_names", "event_categories", "event_notifications", "classified_categories",
        "adult_compliant", "buddy-list", "newuser-config", "ui-config", "advanced-mode", "max-agent-groups",
        "map-server-url", "voice-config", "tutorial_setting", "login-flags", "global-textures",
    )

    fun md5Hex(text: String): String = MessageDigest.getInstance("MD5").digest(text.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }

    /** The grid hashes only the first 16 characters of the password. */
    fun hashPassword(password: String): String = "$1$" + md5Hex(password.take(16))

    /** Split a typed name into first and last. Separators are space, dot or underscore. */
    fun parseName(username: String): Pair<String, String> {
        val name = username.trim()
        var split = name.length
        for (sep in " ._") {
            val at = name.indexOf(sep)
            if (at != -1 && at < split) split = at
        }
        val first = name.substring(0, split).trim()
        val last = (if (split < name.length) name.substring(split + 1) else "").trim().ifEmpty { "Resident" }
        if (first.isEmpty()) {
            throw LoginValidationException(LoginFailureReason.MissingAvatarName, "Enter your avatar name")
        }
        if ((first + last).any { it.code < 0x20 || it in "<>&\"'" }) {
            throw LoginValidationException(
                LoginFailureReason.InvalidAvatarNameCharacters,
                "The avatar name contains characters that are not allowed",
            )
        }
        return first to last
    }

    /**
     * "home" and "last" are accepted directly. A "uri:Region&x&y&z" start must name a region and may
     * carry only three numeric coordinates, so a caller cannot smuggle other login fields.
     */
    fun normalizeStart(start: String): String {
        val value = start.trim().ifEmpty { "last" }
        if (value == "first" || value == "home") return "home"
        if (!value.startsWith("uri:", ignoreCase = true)) return "last"
        val parts = value.substring(4).split('&')
        val region = parts[0]
        val coords = parts.drop(1)
        val validStart = Regex("""[\w .'-]{1,64}""").matches(region) && (coords.isEmpty() || coords.size == 3) &&
            coords.all { Regex("""-?\d{1,4}""").matches(it) }
        if (!validStart) {
            throw LoginValidationException(
                LoginFailureReason.InvalidStartLocation,
                "The start location is not a valid region and position",
            )
        }
        return "uri:" + (listOf(region) + (if (coords.size == 3) coords else listOf("128", "128", "30"))).joinToString("&")
    }

    /** Strip spaces (including Unicode NBSP/thin spaces) and dashes from a typed/pasted authenticator code and cap length. */
    fun sanitizeMfaToken(raw: String): String = raw.filter { ch ->
        !ch.isWhitespace() &&
            ch != '\u00A0' &&
            ch != '\u2007' &&
            ch != '\u202F' &&
            ch != '-' &&
            ch !in '\u2010'..'\u2015' &&
            ch != '\u2212'
    }.take(32)

    fun buildParams(req: LoginRequest): Map<String, Any?> {
        val (first, last) = parseName(req.username)
        if (req.password.isEmpty()) {
            throw LoginValidationException(LoginFailureReason.MissingPassword, "Enter your password")
        }
        val params = LinkedHashMap<String, Any?>()
        params["first"] = first
        params["last"] = last
        params["passwd"] = hashPassword(req.password)
        params["start"] = normalizeStart(req.start)
        params["channel"] = ViewerIdentity.CHANNEL
        val buildVersion = req.viewerVersion.trim().take(32).ifEmpty { ViewerIdentity.VERSION }
        params["version"] = buildVersion
        params["platform"] = "Android"
        params["platform_version"] = req.platformVersion
        params["mac"] = md5Hex(req.deviceId + ":mac")
        params["id0"] = md5Hex(req.deviceId)
        params["viewer_digest"] = md5Hex("${ViewerIdentity.CHANNEL} $buildVersion")
        // Asserted only from the user's actual in-app acceptance / reading — never hardcoded.
        params["agree_to_tos"] = req.tosAccepted
        params["read_critical"] = req.criticalRead
        params["options"] = OPTIONS
        // Second Life's login service requires both `token` and `mfa_hash` string members
        // (empty string when unused) to recognize an MFA-capable viewer and evaluate TOTP
        // submissions. When a fresh authenticator code is provided, send an empty `mfa_hash`
        // so a stale or expired trusted-device hash cannot override or reject the new code.
        val cleanToken = sanitizeMfaToken(req.mfaToken)
        val cleanHash = if (cleanToken.isNotEmpty()) "" else req.mfaHash.trim().take(256)
        params["token"] = cleanToken
        params["mfa_hash"] = cleanHash
        return params
    }

    fun describeFailure(response: Map<String, Any?>): LoginFailure {
        val reason = response["reason"]?.toString()?.trim()?.lowercase().orEmpty()
        val errorCode = response["error_code"]?.toString()?.trim()?.lowercase().orEmpty()
        val known = REASONS[reason] ?: REASONS[errorCode]
        val gridMessage = response["message"]?.toString()?.trim()
        val mfaRequired = reason == "mfa_challenge" ||
            reason == "mfa_failure" ||
            errorCode == "mfa_challenge" ||
            errorCode == "mfa_failure"
        val message = when {
            reason == "critical" && known != null && !gridMessage.isNullOrBlank() ->
                "${known.second} $gridMessage"

            mfaRequired && known != null && !gridMessage.isNullOrBlank() && !gridMessage.equals(known.second, ignoreCase = true) ->
                "${known.second} ($gridMessage)"

            known != null -> known.second

            !gridMessage.isNullOrBlank() -> gridMessage

            else -> "Login failed"
        }
        val code = known?.first ?: if (mfaRequired) "mfa_required" else "login_failed"
        val mfaGridDetail = gridMessage?.takeIf {
            it.isNotBlank() && (known == null || !it.equals(known.second, ignoreCase = true))
        }
        val typedReason = when (code) {
            "mfa_required" -> LoginFailureReason.MfaChallenge(mfaGridDetail)
            "bad_credentials" -> LoginFailureReason.BadCredentials
            "already_logged_in" -> LoginFailureReason.AlreadyLoggedIn
            "terms" -> LoginFailureReason.TermsOfServiceRequired
            "update_required" -> LoginFailureReason.UpdateRequired
            "critical_message" -> LoginFailureReason.CriticalMessage(gridMessage?.takeIf { it.isNotBlank() })
            "account_disabled" -> LoginFailureReason.AccountDisabled
            "mfa_failed" -> LoginFailureReason.MfaFailed(mfaGridDetail)
            else -> LoginFailureReason.GridRefused(gridMessage?.takeIf { it.isNotBlank() })
        }
        return LoginFailure(
            reason = reason,
            code = code,
            mfaRequired = mfaRequired,
            message = message,
            gridMessage = gridMessage,
            typedReason = typedReason,
        )
    }

    /**
     * Maximum XML-RPC login response size (16 MiB). The login response carries account-scaled
     * payloads (`inventory-skeleton`, `inventory-skel-lib`, buddy list, gestures) that routinely
     * exceed 1 MiB for both new users and large-inventory accounts, while still requiring an upper
     * bound matching [Http.DEFAULT_MAX_RESPONSE_BYTES].
     */
    const val MAX_XMLRPC_RESPONSE_BYTES: Int = 16 * 1024 * 1024

    // /get_grid_info is a small fixed-shape document; keep it tightly capped.
    private const val MAX_GRID_INFO_RESPONSE_BYTES: Int = 1 * 1024 * 1024

    private val MULTI_LABEL_PUBLIC_SUFFIXES = setOf(
        "co.uk", "org.uk", "ac.uk", "gov.uk", "me.uk", "net.uk",
        "com.au", "net.au", "org.au", "edu.au", "gov.au",
        "co.nz", "org.nz", "net.nz",
        "co.jp", "or.jp", "ne.jp", "ac.jp", "go.jp",
        "com.br", "org.br", "net.br", "gov.br",
        "com.mx", "org.mx", "com.cn", "org.cn", "net.cn",
        "co.kr", "co.in", "org.in", "net.in", "co.za", "com.sg", "com.hk", "com.tw",
    )

    private fun registrableDomain(rawHost: String): String {
        val host = rawHost.trim().lowercase().trimEnd('.').removeSurrounding("[", "]")
        if (EndpointPolicy.isIpLiteral(host) || '.' !in host) return host
        val labels = host.split('.')
        if (labels.size <= 2) return host
        val lastTwo = "${labels[labels.size - 2]}.${labels[labels.size - 1]}"
        return if (lastTwo in MULTI_LABEL_PUBLIC_SUFFIXES && labels.size >= 3) {
            "${labels[labels.size - 3]}.$lastTwo"
        } else {
            lastTwo
        }
    }

    private fun isLocalHostTarget(rawHost: String): Boolean {
        val host = rawHost.trim().lowercase().removeSurrounding("[", "]")
        if (EndpointPolicy.isLoopbackHost(host)) return true
        if (EndpointPolicy.isIpLiteral(host)) {
            val addr = runCatching { InetAddress.getByName(host) }.getOrNull() ?: return false
            return EndpointPolicy.isDisallowedPublicAddress(addr)
        }
        return false
    }

    /**
     * Validates a login redirect (`indeterminate` `next_url`) or `/get_grid_info` `<login>`
     * override against [initialUrl].
     *
     * Blocks malformed URIs, URL userinfo, `https` -> `http` downgrades, cross-site registrable
     * domain changes, and private/loopback/link-local IP targets (unless [initialUrl] already
     * targets that local host). Throws [LoginFailure] with code `"redirect_blocked"` on violation
     * without including any credentials.
     */
    fun validateLoginRedirectTarget(
        initialUrl: String,
        candidateUrl: String,
        endpointPolicy: EndpointPolicy = EndpointPolicy.PUBLIC_ONLY,
    ): String {
        fun blocked(detail: String, typedReason: LoginFailureReason): Nothing = throw LoginFailure("redirect_blocked", "redirect_blocked", false, detail, typedReason = typedReason)

        val initialUri = try {
            EndpointPolicy.parseHttpUri(initialUrl)
        } catch (_: Exception) {
            blocked("Initial login URL is invalid", LoginFailureReason.RedirectInvalidInitialUrl)
        }
        val candidateUri = try {
            EndpointPolicy.parseHttpUri(candidateUrl)
        } catch (_: Exception) {
            blocked("Blocked invalid login redirect target", LoginFailureReason.RedirectInvalidTarget)
        }

        val initialScheme = initialUri.scheme.lowercase()
        val candidateScheme = candidateUri.scheme.lowercase()
        if (initialScheme == "https" && candidateScheme != "https") {
            blocked("Blocked login redirect downgrading HTTPS to HTTP", LoginFailureReason.RedirectHttpsDowngrade)
        }

        val initialHost = initialUri.host.lowercase().removeSurrounding("[", "]")
        val candidateHost = candidateUri.host.lowercase().removeSurrounding("[", "]")
        val initialIsLocal = isLocalHostTarget(initialHost)

        val sameSite = if (initialHost == candidateHost) {
            true
        } else if (EndpointPolicy.isIpLiteral(initialHost) || EndpointPolicy.isIpLiteral(candidateHost)) {
            false
        } else {
            registrableDomain(initialHost) == registrableDomain(candidateHost)
        }
        if (!sameSite) {
            blocked(
                "Blocked cross-domain login redirect to '$candidateHost'",
                LoginFailureReason.RedirectCrossDomain(candidateHost),
            )
        }

        if (!initialIsLocal) {
            try {
                val _ = endpointPolicy.resolveAndValidate(
                    candidateHost,
                    allowTrustedGridPrivateProxy = candidateScheme == "https",
                )
            } catch (_: UnknownHostException) {
                // Unresolvable hostnames are deferred to transport connection time.
            } catch (e: EndpointBlockedException) {
                blocked(
                    e.message ?: "Blocked login redirect to disallowed target '$candidateHost'",
                    LoginFailureReason.RedirectDisallowedTarget(candidateHost, e.message),
                )
            }
        }

        return candidateUri.toASCIIString()
    }

    /** Log in. Throws [LoginFailure] when the grid refuses, or another exception for transport problems. */
    suspend fun login(
        http: Http,
        req: LoginRequest,
        stepTimeoutMs: Int = DEFAULT_STEP_TIMEOUT_MS,
        overallTimeoutMs: Long = DEFAULT_OVERALL_TIMEOUT_MS,
        maxResponseBytes: Int = MAX_XMLRPC_RESPONSE_BYTES,
        endpointPolicy: EndpointPolicy = EndpointPolicy.PUBLIC_ONLY,
    ): LoginResult = try {
        require(maxResponseBytes >= 0) { "maxResponseBytes must be non-negative: $maxResponseBytes" }
        val initialUrl = EndpointPolicy.requireHttpsOrLoopback(req.grid.loginUrl).toASCIIString()
        kotlinx.coroutines.withTimeout(overallTimeoutMs) {
            var url = initialUrl
            var params = buildParams(req)
            repeat(4) {
                val body = XmlRpc.methodCall("login_to_simulator", params).toByteArray(Charsets.UTF_8)
                val response = try {
                    http.post(
                        url,
                        body,
                        "text/xml",
                        mapOf("Accept" to "text/xml, application/xml"),
                        stepTimeoutMs,
                        maxResponseBytes = maxResponseBytes,
                    )
                } catch (e: HttpResponseTooLargeException) {
                    throw LoginFailure(
                        reason = "response_too_large",
                        code = "response_too_large",
                        mfaRequired = false,
                        message = "The login server's response exceeded the maximum supported size (${formatByteLimit(e.maxBytes)}).",
                        typedReason = LoginFailureReason.ResponseTooLarge(e.maxBytes),
                    )
                }
                if (!response.ok) {
                    throw LoginTransportException(
                        typedReason = LoginFailureReason.HttpStatus(response.status),
                        message = "The login server answered HTTP ${response.status}",
                    )
                }
                val value = try {
                    XmlRpc.parseResponse(response.text)
                } catch (e: XmlRpc.Fault) {
                    throw LoginFailure(
                        reason = "",
                        code = "login_failed",
                        mfaRequired = false,
                        message = "Login failed: ${e.text}",
                        gridMessage = e.text,
                        typedReason = LoginFailureReason.XmlRpcFault(e.text),
                    )
                }

                @Suppress("UNCHECKED_CAST")
                val map = value as? Map<String, Any?> ?: throw IllegalArgumentException("Unexpected login response")
                when (map["login"]?.toString()) {
                    "true" -> return@withTimeout parseResult(map)

                    "indeterminate" -> {
                        // The grid redirects the login to another service, with extra options to request.
                        val next = map["next_url"]?.toString() ?: throw describeFailure(map)
                        url = validateLoginRedirectTarget(initialUrl, next, endpointPolicy)
                        val extra = (map["next_options"] as? List<*>)?.mapNotNull { it?.toString() }.orEmpty()
                        params = params + ("options" to extra.ifEmpty { OPTIONS })
                    }

                    else -> throw describeFailure(map)
                }
            }
            throw LoginFailure(
                reason = "",
                code = "login_failed",
                mfaRequired = false,
                message = "The grid kept redirecting the login.",
                typedReason = LoginFailureReason.TooManyRedirects,
            )
        }
    } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
        val timeoutSec = overallTimeoutMs / 1000
        throw LoginTransportException(
            typedReason = LoginFailureReason.Timeout(timeoutSec),
            message = "Login timed out after ${timeoutSec}s",
            cause = e,
        )
    }

    private fun formatByteLimit(bytes: Int): String = when {
        bytes >= 1024 * 1024 && bytes % (1024 * 1024) == 0 -> "${bytes / (1024 * 1024)} MiB"
        bytes >= 1024 * 1024 -> String.format(java.util.Locale.US, "%.1f MiB", bytes / (1024.0 * 1024.0))
        bytes >= 1024 && bytes % 1024 == 0 -> "${bytes / 1024} KiB"
        else -> "$bytes bytes"
    }

    private const val DEFAULT_STEP_TIMEOUT_MS = 20_000
    private const val DEFAULT_OVERALL_TIMEOUT_MS = 45_000L

    fun parseResult(m: Map<String, Any?>): LoginResult {
        fun str(k: String) = m[k]?.toString() ?: ""
        fun int(k: String) = (m[k] as? Number)?.toInt() ?: str(k).toIntOrNull() ?: 0
        val buddies = (m["buddy-list"] as? List<*>).orEmpty().mapNotNull { b ->
            val bm = b as? Map<*, *> ?: return@mapNotNull null
            val id = bm["buddy_id"]?.toString() ?: return@mapNotNull null
            Buddy(id, (bm["buddy_rights_given"] as? Number)?.toInt() ?: 0, (bm["buddy_rights_has"] as? Number)?.toInt() ?: 0)
        }
        val root = parseFolderIdField(m["inventory-root"])
        val skeleton = parseInventorySkeleton(m["inventory-skeleton"])
        val libraryRoot = parseFolderIdField(m["inventory-lib-root"])
        val libraryOwner = parseAgentIdField(m["inventory-lib-owner"])
        val librarySkeleton = parseInventorySkeleton(m["inventory-skel-lib"])
        val gestures = (m["gestures"] as? List<*>).orEmpty().mapNotNull { g ->
            val gm = g as? Map<*, *> ?: return@mapNotNull null
            val itemId = runCatching { java.util.UUID.fromString(gm["item_id"]?.toString()) }.getOrNull() ?: return@mapNotNull null
            val assetId = runCatching { java.util.UUID.fromString(gm["asset_id"]?.toString()) }.getOrNull() ?: return@mapNotNull null
            itemId to assetId
        }
        val rawMapServerUrl = when (val v = m["map-server-url"]) {
            is String -> v
            is List<*> -> v.firstOrNull()?.toString().orEmpty()
            else -> v?.toString().orEmpty()
        }
        val mapServerUrl = sanitizeOptionalHttpUrl(rawMapServerUrl).trimEnd('/').takeIf { it.isNotEmpty() }
        val agentAccess = MaturityRating.fromWire(m["agent_access"]?.toString())
        val agentAccessMax = MaturityRating.fromWire(m["agent_access_max"]?.toString())
        require(str("agent_id").isNotEmpty() && str("session_id").isNotEmpty()) { "The login response is missing the agent or session id" }
        return LoginResult(
            agentId = str("agent_id"), sessionId = str("session_id"), secureSessionId = str("secure_session_id"),
            circuitCode = int("circuit_code"), simIp = str("sim_ip"), simPort = int("sim_port"),
            seedCapability = str("seed_capability"),
            firstName = str("first_name").trim('"'), lastName = str("last_name").trim('"'),
            regionX = int("region_x"), regionY = int("region_y"),
            message = str("message"), buddies = buddies, inventoryRootId = root, inventorySkeleton = skeleton,
            libraryRootId = libraryRoot, libraryOwnerId = libraryOwner, librarySkeleton = librarySkeleton,
            activeGestures = gestures,
            mfaHash = m["mfa_hash"]?.toString()?.trim()?.takeIf { it.isNotEmpty() },
            mapServerUrl = mapServerUrl,
            agentAccess = agentAccess,
            agentAccessMax = agentAccessMax,
            raw = m,
        )
    }

    private fun parseFolderIdField(raw: Any?): String? = when (raw) {
        is List<*> -> when (val first = raw.firstOrNull()) {
            is Map<*, *> -> first["folder_id"]?.toString()
            is String -> first
            else -> null
        }

        is Map<*, *> -> raw["folder_id"]?.toString()

        is String -> raw

        else -> null
    }?.trim()?.takeIf { it.isNotEmpty() }

    private fun parseAgentIdField(raw: Any?): String? = when (raw) {
        is List<*> -> when (val first = raw.firstOrNull()) {
            is Map<*, *> -> first["agent_id"]?.toString()
            is String -> first
            else -> null
        }

        is Map<*, *> -> raw["agent_id"]?.toString()

        is String -> raw

        else -> null
    }?.trim()?.takeIf { it.isNotEmpty() }

    internal fun parseInventorySkeleton(raw: Any?): List<InventoryFolder> = (raw as? List<*>).orEmpty().mapNotNull { f ->
        val fm = f as? Map<*, *> ?: return@mapNotNull null
        val id = runCatching { java.util.UUID.fromString(fm["folder_id"]?.toString()) }.getOrNull() ?: return@mapNotNull null
        val parent = runCatching { java.util.UUID.fromString(fm["parent_id"]?.toString()) }.getOrNull()
            ?.takeIf { it.mostSignificantBits != 0L || it.leastSignificantBits != 0L }
        InventoryFolder(
            id = id,
            parentId = parent,
            name = fm["name"]?.toString() ?: "",
            typeDefault = (fm["type_default"] as? Number)?.toInt() ?: -1,
            version = (fm["version"] as? Number)?.toInt() ?: 0,
            thumbnailId = app.linkpoint.core.inventory.parseLlsdThumbnailId(fm["thumbnail"]),
        )
    }

    /**
     * Validate and normalize a user-supplied or `/get_grid_info` login URI.
     * Bare `host` / `host:port` inputs default to `http://` unless [requireExplicitScheme] is set.
     * Rejects non-HTTP(S) schemes (`ftp://`, `secondlife://`, `file://`, `javascript:`, etc.).
     */
    fun normalizeLoginUri(rawUri: String, requireExplicitScheme: Boolean = false): String {
        val trimmed = rawUri.trim()
        require(trimmed.isNotEmpty()) { "Enter a grid login URI" }
        require(trimmed.none { it.isWhitespace() || it.code < 0x20 }) { "The grid login URI contains invalid characters" }

        val candidate = if ("://" in trimmed) {
            val scheme = trimmed.substringBefore("://").lowercase()
            require(scheme == "http" || scheme == "https") { "Only http:// and https:// grid URIs are supported" }
            "$scheme://${trimmed.substringAfter("://")}"
        } else {
            require(!requireExplicitScheme) { "Only http:// and https:// grid URIs are supported" }
            if (!trimmed.startsWith("[")) {
                val authority = trimmed.substringBefore('/').substringBefore('?').substringBefore('#')
                if (':' in authority) {
                    val port = authority.substringAfter(':').toIntOrNull()
                    require(port != null && port in 1..65535) { "Only http:// and https:// grid URIs are supported" }
                }
            }
            "http://$trimmed"
        }

        val uri = try {
            URI(candidate)
        } catch (e: Exception) {
            throw IllegalArgumentException("Enter a valid grid login URI", e)
        }
        require(uri.userInfo == null) { "Grid URIs must not include a username or password" }
        val host = uri.host?.takeIf { it.isNotBlank() } ?: throw IllegalArgumentException("Enter a valid grid host")
        require(uri.port == -1 || uri.port in 1..65535) { "Enter a valid port number" }

        val path = uri.path.orEmpty()
        val strippedPath = when {
            path.endsWith("/get_grid_info/", ignoreCase = true) -> path.dropLast("get_grid_info/".length)
            path.endsWith("/get_grid_info", ignoreCase = true) -> path.dropLast("get_grid_info".length)
            else -> path
        }
        val finalPath = strippedPath.ifEmpty { "/" }
        val scheme = uri.scheme.lowercase()
        val effectivePort = when {
            scheme == "http" && uri.port == 80 -> -1
            scheme == "https" && uri.port == 443 -> -1
            else -> uri.port
        }
        return URI(scheme, null, host.lowercase(), effectivePort, finalPath, uri.query, null).toASCIIString()
    }

    /** Derive the OpenSim `/get_grid_info` probe URL for a login URI. */
    fun gridInfoUrlFor(loginUri: String): String {
        val normalized = normalizeLoginUri(loginUri)
        val uri = URI(normalized)
        val path = uri.path.orEmpty()
        val infoPath = when {
            path.isEmpty() || path == "/" -> "/get_grid_info"
            path.endsWith("/") -> "${path}get_grid_info"
            else -> "/get_grid_info"
        }
        return URI(uri.scheme, null, uri.host, uri.port, infoPath, null, null).toASCIIString()
    }

    /** Validate an optional HTTP(S) URL, rejecting non-HTTP(S) schemes, userInfo, or blank hosts. */
    fun sanitizeOptionalHttpUrl(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return ""
        val uri = runCatching { URI(trimmed) }.getOrNull() ?: return ""
        val scheme = uri.scheme?.lowercase() ?: return ""
        if ((scheme != "http" && scheme != "https") || uri.userInfo != null || uri.host.isNullOrBlank()) return ""
        return trimmed
    }

    /** Validate an optional external HTTPS URL, accepting only public `https://` hosts without userInfo. */
    fun sanitizeOptionalHttpsUrl(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return ""
        val uri = runCatching { URI(trimmed) }.getOrNull() ?: return ""
        val scheme = uri.scheme?.lowercase() ?: return ""
        if (scheme != "https" || uri.rawUserInfo != null || uri.userInfo != null || uri.host.isNullOrBlank()) return ""
        if (!StreamUrlResolver.isPlayableHttpUrl(trimmed)) return ""
        return trimmed
    }

    internal fun defaultGridLabel(normalizedLoginUri: String): String {
        val uri = runCatching { URI(normalizedLoginUri) }.getOrNull() ?: return normalizedLoginUri
        val host = uri.host ?: return normalizedLoginUri
        return if (uri.port != -1) "$host:${uri.port}" else host
    }

    /** Deterministic, DNS-safe custom grid key that cannot collide with built-in preset keys. */
    fun customGridKey(loginUrl: String, gridNick: String = ""): String {
        val canonical = normalizeLoginUri(loginUrl)
        val base = gridNick.trim().ifEmpty { runCatching { URI(canonical).host }.getOrNull().orEmpty() }
        val slug = base.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-').take(24).ifEmpty { "grid" }
        val digest = md5Hex(canonical).take(8)
        return "custom-$slug-$digest"
    }

    /** Parse an OpenSim `/get_grid_info` XML response, returning null if malformed or not `<gridinfo>`. */
    fun parseGridInfoXml(xml: String): ProbedGridInfo? {
        val trimmed = xml.trim()
        if (trimmed.isEmpty()) return null
        val doc = try {
            XmlSupport.parseDocument(trimmed.toByteArray(Charsets.UTF_8))
        } catch (_: Exception) {
            return null
        }
        val root = doc.documentElement ?: return null
        if (!root.tagName.equals("gridinfo", ignoreCase = true)) return null
        val fields = LinkedHashMap<String, String>()
        for (child in XmlSupport.childElements(root)) {
            fields[child.tagName.lowercase()] = (child.textContent ?: "").trim()
        }
        val rawLogin = fields["login"].orEmpty()
        val validLogin = if (rawLogin.isNotEmpty()) {
            runCatching { normalizeLoginUri(rawLogin, requireExplicitScheme = true) }.getOrDefault("")
        } else {
            ""
        }
        val welcome = sanitizeOptionalHttpUrl(fields["welcome"].orEmpty())
        val destinations = sanitizeOptionalHttpUrl(
            fields["destination"]?.takeIf { it.isNotBlank() } ?: fields["destinations"].orEmpty(),
        )
        val register = sanitizeOptionalHttpUrl(fields["register"].orEmpty())
        val password = sanitizeOptionalHttpUrl(fields["password"].orEmpty())
        val help = sanitizeOptionalHttpUrl(fields["help"].orEmpty())
        return ProbedGridInfo(
            gridNick = fields["gridnick"].orEmpty(),
            gridName = fields["gridname"].orEmpty(),
            loginUrl = validLogin,
            splashUrl = welcome,
            destinationsUrl = destinations,
            registerUrl = register,
            passwordUrl = password,
            helpUrl = help,
        )
    }

    /**
     * Normalize [rawUri], probe `/get_grid_info` for `gridnick`, `gridname`, and `login`, and
     * fall back to the normalized [rawUri] as `loginUrl` when `/get_grid_info` returns 404 or fails.
     */
    suspend fun resolveCustomGrid(http: Http, rawUri: String, customLabel: String = ""): Grid {
        val fallbackLoginUrl = normalizeLoginUri(rawUri)
        val probeUrl = gridInfoUrlFor(fallbackLoginUrl)
        val probed = runCatching {
            val response = http.get(
                probeUrl,
                mapOf("Accept" to "application/xml, text/xml"),
                10_000,
                maxResponseBytes = MAX_GRID_INFO_RESPONSE_BYTES,
            )
            if (response.ok) parseGridInfoXml(response.text) else null
        }.onFailure { error ->
            if (error is CancellationException) throw error
        }.getOrNull()
        val resolvedLoginUrl = probed?.loginUrl?.takeIf { it.isNotEmpty() }?.let { candidate ->
            validateLoginRedirectTarget(fallbackLoginUrl, candidate)
        } ?: fallbackLoginUrl
        val label = customLabel.trim()
            .ifEmpty { probed?.gridName.orEmpty() }
            .ifEmpty { probed?.gridNick.orEmpty() }
            .ifEmpty { defaultGridLabel(resolvedLoginUrl) }
            .take(120)
        val key = customGridKey(resolvedLoginUrl, probed?.gridNick.orEmpty())
        return Grid(
            key = key,
            label = label,
            loginUrl = resolvedLoginUrl,
            splashUrl = probed?.splashUrl.orEmpty(),
            destinationsUrl = probed?.destinationsUrl.orEmpty(),
            gridInfoUrl = if (probed != null) probeUrl else "",
            registerUrl = probed?.registerUrl.orEmpty(),
            passwordUrl = probed?.passwordUrl.orEmpty(),
            helpUrl = probed?.helpUrl.orEmpty(),
        )
    }
}
