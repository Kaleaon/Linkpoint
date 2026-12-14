package app.linkpoint.core.net

import java.io.IOException
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.URI
import java.net.UnknownHostException

/**
 * Thrown when a network transport blocks a connection, redirect, or capability URL
 * because it violates the active [EndpointPolicy] or HTTPS/redirect security rules.
 */
class EndpointBlockedException(message: String) : IOException(message)

/**
 * Controls which IP address ranges network transports ([UrlConnectionHttp], `OkHttpViewerHttp`,
 * [Circuit], [Caps], and `ViewerSession`) may contact.
 *
 * Defaults to [PUBLIC_ONLY], which blocks loopback, RFC 1918 private, link-local, CGNAT,
 * unique-local IPv6, multicast, unspecified, reserved, and IPv4-mapped IPv6 targets.
 * Callers connecting to `Grid.LOCAL`, an explicit local OpenSim server, or loopback test
 * harnesses must opt in explicitly via [ALLOW_LOCAL] or [dynamic].
 */
class EndpointPolicy private constructor(
    private val allowLocalProvider: () -> Boolean,
    private val hostResolver: (String) -> List<InetAddress> = { InetAddress.getAllByName(it).toList() },
) {
    /** True when loopback and private network endpoints are currently permitted by this policy. */
    val allowsLocal: Boolean get() = allowLocalProvider()

    /** Returns true if [address] is permitted by this policy. */
    fun isAllowed(address: InetAddress): Boolean = allowsLocal || !isDisallowedPublicAddress(address)

    /** Throws [EndpointBlockedException] if [address] is disallowed by this policy. */
    fun validateAddress(address: InetAddress, context: String = address.hostAddress.orEmpty()) {
        if (!isAllowed(address)) {
            throw EndpointBlockedException(
                "Blocked non-public endpoint ${address.hostAddress} ($context) under public-only policy",
            )
        }
    }

    /**
     * Performs a zero-DNS check on [host], rejecting empty hosts and, under [PUBLIC_ONLY],
     * loopback hostnames and disallowed IP literals immediately without invoking [hostResolver].
     */
    fun validateHostLiteral(host: String) {
        val cleanHost = host.trim().removeSurrounding("[", "]")
        if (cleanHost.isEmpty()) {
            throw EndpointBlockedException("Empty host is not permitted")
        }
        if (!allowsLocal) {
            if (isLoopbackHost(cleanHost) || isIpv4MappedIpv6Literal(cleanHost)) {
                throw EndpointBlockedException(
                    "Blocked non-public host $cleanHost under public-only policy",
                )
            }
            val literalAddress = parseIpLiteralOrNull(cleanHost)
            if (literalAddress != null) {
                validateAddress(literalAddress, cleanHost)
            }
        }
    }

    /**
     * Resolves [host] to all its [InetAddress] records and validates that every address is
     * permitted by this policy. Callers should connect directly to one of the returned
     * [InetAddress] instances to prevent DNS rebinding.
     */
    fun resolveAndValidate(host: String): List<InetAddress> {
        validateHostLiteral(host)
        val cleanHost = host.trim().removeSurrounding("[", "]")
        val resolved = try {
            hostResolver(cleanHost)
        } catch (e: UnknownHostException) {
            throw e
        }
        if (resolved.isEmpty()) {
            throw UnknownHostException(cleanHost)
        }
        for (addr in resolved) {
            validateAddress(addr, cleanHost)
        }
        return resolved
    }

    /**
     * Validates that [rawUrl] is a syntactically valid `http(s)` URL without userinfo and
     * whose host is permitted by this policy.
     *
     * When [allowUnresolvedHost] is true (e.g., filtering capability URLs in offline tests),
     * literal IP / loopback violations are still rejected immediately while DNS-unresolvable
     * public hostnames are deferred to transport connection time.
     */
    fun validateUrl(rawUrl: String, allowUnresolvedHost: Boolean = false): URI {
        val uri = parseHttpUri(rawUrl)
        val host = uri.host ?: throw EndpointBlockedException("URL is missing a host")
        try {
            resolveAndValidate(host)
        } catch (e: UnknownHostException) {
            if (!allowUnresolvedHost) throw e
        }
        return uri
    }

    /** Returns true if [rawUrl] passes [validateUrl] with [allowUnresolvedHost] = true. */
    fun isUrlAllowed(rawUrl: String): Boolean = try {
        validateUrl(rawUrl, allowUnresolvedHost = true)
        true
    } catch (_: Exception) {
        false
    }

    /**
     * Syntactically validates an HTTP 3xx redirect target from [currentUri] to [locationHeader]
     * for [method] without invoking [hostResolver].
     *
     * Enforces:
     * 1. Valid `http(s)` scheme with no userinfo and a non-blank host.
     * 2. No `https` -> `http` scheme downgrade.
     * 3. No cross-host or cross-scheme redirects on `POST` requests (prevents credential forwarding).
     * 4. Zero-DNS literal host check via [validateHostLiteral].
     */
    fun validateRedirectUri(
        method: String,
        currentUri: URI,
        locationHeader: String,
    ): URI {
        val trimmed = locationHeader.trim()
        if (trimmed.isEmpty()) {
            throw EndpointBlockedException("Empty redirect Location header")
        }
        val resolvedUri = try {
            currentUri.resolve(trimmed)
        } catch (e: IllegalArgumentException) {
            throw EndpointBlockedException("Malformed redirect Location header: ${e.message}")
        }
        val scheme = resolvedUri.scheme?.lowercase()
        if (scheme != "http" && scheme != "https") {
            throw EndpointBlockedException("Blocked redirect to unsupported scheme '$scheme'")
        }
        if (resolvedUri.userInfo != null) {
            throw EndpointBlockedException("Blocked redirect containing URL userinfo")
        }
        val nextHost = resolvedUri.host?.takeIf { it.isNotBlank() }
            ?: throw EndpointBlockedException("Blocked redirect missing target host")

        val currentScheme = currentUri.scheme?.lowercase()
        if (currentScheme == "https" && scheme != "https") {
            throw EndpointBlockedException("Blocked HTTPS-to-HTTP redirect downgrade to $nextHost")
        }

        val upperMethod = method.uppercase()
        if (upperMethod == "POST") {
            val currentHost = currentUri.host.orEmpty()
            val sameScheme = currentScheme == scheme
            val sameHost = currentHost.equals(nextHost, ignoreCase = true)
            if (!sameScheme || !sameHost) {
                throw EndpointBlockedException(
                    "Blocked cross-origin POST redirect from $currentScheme://$currentHost to $scheme://$nextHost",
                )
            }
        }

        validateHostLiteral(nextHost)
        return resolvedUri
    }

    /**
     * Validates an HTTP 3xx redirect hop from [currentUri] to [locationHeader] for [method].
     *
     * Enforces:
     * 1. Valid `http(s)` scheme with no userinfo.
     * 2. No `https` -> `http` scheme downgrade.
     * 3. No cross-host or cross-scheme redirects on `POST` requests (prevents credential forwarding).
     * 4. Target host resolves only to addresses permitted by this [EndpointPolicy].
     */
    fun validateRedirectHop(
        method: String,
        currentUri: URI,
        locationHeader: String,
    ): Pair<URI, List<InetAddress>> {
        val resolvedUri = validateRedirectUri(method, currentUri, locationHeader)
        val addresses = resolveAndValidate(resolvedUri.host)
        return resolvedUri to addresses
    }

    companion object {
        /** Default strict policy: permits only globally routable public IP addresses. */
        val PUBLIC_ONLY: EndpointPolicy = EndpointPolicy(allowLocalProvider = { false })

        /** Explicit local policy: permits loopback and private network addresses. */
        val ALLOW_LOCAL: EndpointPolicy = EndpointPolicy(allowLocalProvider = { true })

        /** Dynamic policy delegating to [provider] on each check. */
        fun dynamic(provider: () -> EndpointPolicy): EndpointPolicy = EndpointPolicy(
            allowLocalProvider = { provider().allowsLocal },
            hostResolver = { host -> provider().hostResolver(host) },
        )

        fun withResolver(
            allowsLocal: Boolean,
            hostResolver: (String) -> List<InetAddress>,
        ): EndpointPolicy = EndpointPolicy(
            allowLocalProvider = { allowsLocal },
            hostResolver = hostResolver,
        )

        /**
         * Matches exact loopback host literals (`localhost`, `127.0.0.1`, `::1`, `0:0:0:0:0:0:0:1`,
         * and Android emulator host `10.0.2.2`). Never matches public hostnames or prefix-spoofed
         * domains such as `127.0.0.1.attacker.example` or `localhost.attacker.example`.
         */
        fun isLoopbackHost(rawHost: String?): Boolean {
            val host = rawHost?.trim()?.lowercase()?.removeSurrounding("[", "]") ?: return false
            return host == "localhost" ||
                host == "127.0.0.1" ||
                host == "::1" ||
                host == "0:0:0:0:0:0:0:1" ||
                host == "10.0.2.2"
        }

        /**
         * Returns true when [rawUrl] syntactically targets an explicit local or private host
         * literal (loopback, emulator `10.0.2.2`, RFC 1918, link-local, or ULA). Used by
         * `ViewerHost` to scope local transport policy strictly from user-entered grid URLs.
         */
        fun isExplicitLocalUrl(rawUrl: String): Boolean {
            val uri = runCatching { URI(rawUrl.trim()) }.getOrNull() ?: return false
            val host = uri.host?.trim()?.removeSurrounding("[", "]") ?: return false
            if (isLoopbackHost(host)) return true
            if (!isIpLiteral(host)) return false
            val addr = runCatching { InetAddress.getByName(host) }.getOrNull() ?: return false
            return isDisallowedPublicAddress(addr)
        }

        /**
         * Parses [rawUrl] as a strict `http` or `https` [URI] with a non-blank host and no userinfo.
         */
        fun parseHttpUri(rawUrl: String): URI {
            val trimmed = rawUrl.trim()
            if (trimmed.isEmpty()) throw IllegalArgumentException("URL must not be empty")
            val uri = try {
                URI(trimmed)
            } catch (e: Exception) {
                throw IllegalArgumentException("Invalid URL", e)
            }
            val scheme = uri.scheme?.lowercase()
            if (scheme != "http" && scheme != "https") {
                throw IllegalArgumentException("Only http(s) URLs are supported")
            }
            if (uri.userInfo != null) {
                throw IllegalArgumentException("URL must not contain userinfo")
            }
            if (uri.host.isNullOrBlank()) {
                throw IllegalArgumentException("URL is missing a host")
            }
            if (uri.port != -1 && uri.port !in 1..65535) {
                throw IllegalArgumentException("URL port is out of range")
            }
            return uri
        }

        /**
         * Enforces HTTPS for all non-loopback hosts. Cleartext `http://` is permitted only when
         * [allowLoopback] is true and the parsed host is an exact loopback literal ([isLoopbackHost]).
         * Throws [IllegalArgumentException] on violation without including any secrets.
         */
        fun requireHttpsOrLoopback(rawUrl: String, allowLoopback: Boolean = true): URI {
            val uri = parseHttpUri(rawUrl)
            val scheme = uri.scheme.lowercase()
            if (scheme == "https") return uri
            if (allowLoopback && isLoopbackHost(uri.host)) return uri
            throw IllegalArgumentException(
                "HTTPS is required for remote host '${uri.host}' (cleartext http:// is only allowed for loopback)",
            )
        }

        /**
         * Returns true if [address] falls into any non-public range that must be blocked under
         * [PUBLIC_ONLY]:
         * - Loopback: `127.0.0.0/8`, `::1`
         * - RFC 1918 private: `10.0.0.0/8`, `172.16.0.0/12`, `192.168.0.0/16`
         * - Link-local: `169.254.0.0/16`, `fe80::/10`
         * - CGNAT (RFC 6598): `100.64.0.0/10`
         * - Unique local IPv6 (RFC 4193): `fc00::/7`
         * - Deprecated site-local IPv6: `fec0::/10`
         * - Multicast: `224.0.0.0/4`, `ff00::/8`
         * - Unspecified / "this network": `0.0.0.0/8`, `::`
         * - Reserved / broadcast: `240.0.0.0/4`
         * - IPv4-mapped IPv6: `::ffff:0:0/96`
         */
        fun isDisallowedPublicAddress(address: InetAddress): Boolean {
            if (address.isAnyLocalAddress ||
                address.isLoopbackAddress ||
                address.isLinkLocalAddress ||
                address.isSiteLocalAddress ||
                address.isMulticastAddress
            ) {
                return true
            }
            val bytes = address.address
            return when {
                address is Inet4Address || bytes.size == 4 -> isDisallowedIpv4(bytes)
                address is Inet6Address || bytes.size == 16 -> isDisallowedIpv6(bytes)
                else -> true
            }
        }

        private fun isDisallowedIpv4(b: ByteArray): Boolean {
            if (b.size != 4) return true
            val b0 = b[0].toInt() and 0xFF
            val b1 = b[1].toInt() and 0xFF
            return when {
                b0 == 0 -> true

                // 0.0.0.0/8 unspecified
                b0 == 10 -> true

                // 10.0.0.0/8 RFC 1918
                b0 == 100 && (b1 and 0xC0) == 64 -> true

                // 100.64.0.0/10 CGNAT
                b0 == 127 -> true

                // 127.0.0.0/8 loopback
                b0 == 169 && b1 == 254 -> true

                // 169.254.0.0/16 link-local
                b0 == 172 && b1 in 16..31 -> true

                // 172.16.0.0/12 RFC 1918
                b0 == 192 && b1 == 168 -> true

                // 192.168.0.0/16 RFC 1918
                (b0 and 0xF0) == 224 -> true

                // 224.0.0.0/4 multicast
                (b0 and 0xF0) == 240 -> true

                // 240.0.0.0/4 reserved & broadcast
                else -> false
            }
        }

        private fun isDisallowedIpv6(b: ByteArray): Boolean {
            if (b.size != 16) return true
            // Unspecified :: (all 0) or loopback ::1
            var allZeroPrefix = true
            for (i in 0 until 15) {
                if (b[i].toInt() != 0) {
                    allZeroPrefix = false
                    break
                }
            }
            if (allZeroPrefix && (b[15].toInt() == 0 || b[15].toInt() == 1)) return true

            // IPv4-mapped IPv6 ::ffff:0:0/96
            var ipv4Mapped = true
            for (i in 0 until 10) {
                if (b[i].toInt() != 0) {
                    ipv4Mapped = false
                    break
                }
            }
            if (ipv4Mapped && (b[10].toInt() and 0xFF) == 0xFF && (b[11].toInt() and 0xFF) == 0xFF) {
                return true
            }

            val b0 = b[0].toInt() and 0xFF
            val b1 = b[1].toInt() and 0xFF
            return when {
                (b0 and 0xFE) == 0xFC -> true

                // fc00::/7 unique local (ULA)
                b0 == 0xFE && (b1 and 0xC0) == 0x80 -> true

                // fe80::/10 link-local
                b0 == 0xFE && (b1 and 0xC0) == 0xC0 -> true

                // fec0::/10 deprecated site-local
                b0 == 0xFF -> true

                // ff00::/8 multicast
                else -> false
            }
        }

        internal fun isIpv4MappedIpv6Literal(host: String): Boolean {
            val h = host.trim().lowercase().removeSurrounding("[", "]")
            return h.startsWith("::ffff:") ||
                h.startsWith("0:0:0:0:0:ffff:") ||
                h.startsWith("0000:0000:0000:0000:0000:ffff:")
        }

        internal fun isIpLiteral(host: String): Boolean {
            val h = host.trim().removeSurrounding("[", "]")
            if (h.isEmpty()) return false
            if (':' in h) return true // IPv6 literal
            val parts = h.split('.')
            return parts.size == 4 && parts.all { p -> p.isNotEmpty() && p.all { it.isDigit() } && (p.toIntOrNull() in 0..255) }
        }

        private fun parseIpLiteralOrNull(cleanHost: String): InetAddress? {
            if (cleanHost.isEmpty()) return null
            if (':' in cleanHost) {
                // Only parse strict IPv6 literal characters to guarantee zero DNS lookups.
                val validIpv6Chars = cleanHost.all { ch ->
                    ch in '0'..'9' || ch in 'a'..'f' || ch in 'A'..'F' || ch == ':' || ch == '.'
                }
                if (!validIpv6Chars) return null
                return runCatching { InetAddress.getByName(cleanHost) }.getOrNull()
            }
            val parts = cleanHost.split('.')
            if (parts.size != 4) return null
            val bytes = ByteArray(4)
            for (i in 0 until 4) {
                val p = parts[i]
                if (p.isEmpty() || !p.all { it.isDigit() }) return null
                val octet = p.toIntOrNull() ?: return null
                if (octet !in 0..255) return null
                bytes[i] = octet.toByte()
            }
            return runCatching { InetAddress.getByAddress(cleanHost, bytes) }.getOrNull()
        }
    }
}
