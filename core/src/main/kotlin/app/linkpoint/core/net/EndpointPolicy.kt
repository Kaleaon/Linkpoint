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
 * Controls which IP address ranges network transports (`OkHttpViewerHttp`, [Circuit], [Caps],
 * and `ViewerSession`) may contact.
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

    /**
     * Throws [EndpointBlockedException] if [address] is disallowed by this policy.
     *
     * When [allowTrustedGridPrivateProxy] is true (HTTPS-verified callers only), RFC 1918 /
     * CGNAT / ULA proxy addresses (excluding emulator host loopback `10.0.2.2`) are permitted for
     * Linden Lab grid hostnames because TLS hostname verification still authenticates the peer.
     * Plain-UDP and cleartext HTTP callers must leave [allowTrustedGridPrivateProxy] as `false`.
     */
    fun validateAddress(
        address: InetAddress,
        context: String = address.hostAddress.orEmpty(),
        allowTrustedGridPrivateProxy: Boolean = false,
    ) {
        if (!isAllowed(address) && !(allowTrustedGridPrivateProxy && isTrustedGridProxyAddress(address, context))) {
            throw EndpointBlockedException(
                "Blocked non-public endpoint ${address.hostAddress} ($context) under public-only policy",
            )
        }
    }

    /**
     * Some networks (cloud device farms, carrier NAT, split-DNS VPNs) resolve public
     * hostnames to RFC 1918 / CGNAT / ULA proxy addresses. For Linden Lab's own grid
     * hostnames over HTTPS that is not a rebinding attack: HTTPS hostname verification still
     * authenticates the endpoint, and blocking it makes Second Life login impossible
     * on those networks. Only private-proxy ranges (excluding Android emulator loopback
     * `10.0.2.2`) are excused, only for an exact lindenlab.com / secondlife.com hostname
     * when the caller explicitly opts in for HTTPS; loopback, link-local, multicast,
     * reserved, plain-UDP, cleartext HTTP, and every other host stay blocked.
     */
    private fun isTrustedGridProxyAddress(address: InetAddress, context: String): Boolean = isTrustedGridHost(context) && isPrivateProxyAddress(address)

    private fun isPrivateProxyAddress(address: InetAddress): Boolean {
        if (address.isAnyLocalAddress ||
            address.isLoopbackAddress ||
            address.isLinkLocalAddress ||
            address.isMulticastAddress
        ) {
            return false
        }
        val bytes = address.address
        return when (bytes.size) {
            4 -> {
                val b0 = bytes[0].toInt() and 0xFF
                val b1 = bytes[1].toInt() and 0xFF
                val b2 = bytes[2].toInt() and 0xFF
                val b3 = bytes[3].toInt() and 0xFF
                // Exclude Android emulator host loopback (10.0.2.2), consistent with isLoopbackHost.
                if (b0 == 10 && b1 == 0 && b2 == 2 && b3 == 2) {
                    return false
                }
                b0 == 10 ||
                    (b0 == 172 && b1 in 16..31) ||
                    (b0 == 192 && b1 == 168) ||
                    (b0 == 100 && (b1 and 0xC0) == 64)
            }

            16 -> (bytes[0].toInt() and 0xFE) == 0xFC

            // fc00::/7 unique local
            else -> false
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
            } else if (':' in cleanHost) {
                throw EndpointBlockedException(
                    "Blocked malformed IPv6 literal $cleanHost under public-only policy",
                )
            }
        }
    }

    /**
     * Resolves [host] to all its [InetAddress] records and validates that every address is
     * permitted by this policy. Callers should connect directly to one of the returned
     * [InetAddress] instances to prevent DNS rebinding.
     */
    fun resolveAndValidate(
        host: String,
        allowTrustedGridPrivateProxy: Boolean = false,
    ): List<InetAddress> {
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
            validateAddress(
                addr,
                cleanHost,
                allowTrustedGridPrivateProxy = allowTrustedGridPrivateProxy,
            )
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
        val isHttps = uri.scheme.equals("https", ignoreCase = true)
        try {
            val _ = resolveAndValidate(host, allowTrustedGridPrivateProxy = isHttps)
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
        val isHttps = resolvedUri.scheme.equals("https", ignoreCase = true)
        val addresses = resolveAndValidate(resolvedUri.host, allowTrustedGridPrivateProxy = isHttps)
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
         * True only for Linden Lab's own grid hostnames (`lindenlab.com`,
         * `secondlife.com`, and their subdomains). Suffix-spoofed hosts such as
         * `login.agni.lindenlab.com.evil.example` never match.
         */
        fun isTrustedGridHost(rawHost: String?): Boolean {
            val host = rawHost?.trim()?.lowercase()?.removeSurrounding("[", "]")?.trimEnd('.')
                ?: return false
            return host == "lindenlab.com" ||
                host.endsWith(".lindenlab.com") ||
                host == "secondlife.com" ||
                host.endsWith(".secondlife.com")
        }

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
            val addr = parseIpLiteralOrNull(host) ?: return false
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
         * Parcel media/music scope for cleartext: Second Life parcel streams
         * live on arbitrary third-party hosts and are commonly plain HTTP, so
         * `http://` is permitted for public non-grid hosts (the media clients
         * additionally enforce public-only DNS/IPs and redirect validation).
         * Cleartext to Linden Lab grid hosts is never permitted here, and
         * loopback/private IP literals stay blocked. Credentials, caps,
         * login, splash, updater, and MCP traffic do not use this scope;
         * they keep [requireHttpsOrLoopback] / `wss://` enforcement.
         */
        fun isParcelMediaUrlAllowed(rawUrl: String): Boolean {
            val uri = runCatching { parseHttpUri(rawUrl) }.getOrNull() ?: return false
            val host = uri.host ?: return false
            if (uri.scheme.equals("http", ignoreCase = true) && isTrustedGridHost(host)) {
                return false
            }
            return runCatching { PUBLIC_ONLY.validateHostLiteral(host) }.isSuccess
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
         * - Local-use NAT64 (RFC 8215): `64:ff9b:1::/48`
         * - Embedded non-public IPv4 in IPv4-translated (`::ffff:0:0:0/96`),
         *   IPv4-compatible (`::/96`), or NAT64 well-known (`64:ff9b::/96`) IPv6 prefixes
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
                address is Inet4Address || bytes.size == 4 -> isDisallowedIpv4Bytes(bytes)
                address is Inet6Address || bytes.size == 16 -> isDisallowedIpv6Bytes(bytes)
                else -> true
            }
        }

        internal fun isDisallowedIpv4Bytes(b: ByteArray): Boolean {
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

        internal fun isDisallowedIpv6Bytes(
            b: ByteArray,
            blockAllIpv4Mapped: Boolean = true,
        ): Boolean {
            if (b.size != 16) return true
            // Unspecified :: (all 0) or loopback ::1
            if (isZeroRange(b, 0, 15) && (b[15].toInt() == 0 || b[15].toInt() == 1)) {
                return true
            }

            // IPv4-mapped IPv6 ::ffff:0:0/96
            if (isIpv4MappedPrefix(b)) {
                return blockAllIpv4Mapped || isDisallowedIpv4Bytes(b.copyOfRange(12, 16))
            }

            // IPv4-translated IPv6 ::ffff:0:0:0/96 (RFC 2765)
            if (isZeroRange(b, 0, 8) &&
                (b[8].toInt() and 0xFF) == 0xFF &&
                (b[9].toInt() and 0xFF) == 0xFF &&
                b[10].toInt() == 0 &&
                b[11].toInt() == 0
            ) {
                return isDisallowedIpv4Bytes(b.copyOfRange(12, 16))
            }

            // IPv4-compatible IPv6 ::/96 (deprecated RFC 4291)
            if (isZeroRange(b, 0, 12)) {
                return isDisallowedIpv4Bytes(b.copyOfRange(12, 16))
            }

            val b0 = b[0].toInt() and 0xFF
            val b1 = b[1].toInt() and 0xFF
            val b2 = b[2].toInt() and 0xFF
            val b3 = b[3].toInt() and 0xFF

            // NAT64 local-use prefix 64:ff9b:1::/48 (RFC 8215)
            if (b0 == 0x00 && b1 == 0x64 && b2 == 0xFF && b3 == 0x9B &&
                b[4].toInt() == 0x00 && (b[5].toInt() and 0xFF) == 0x01
            ) {
                return true
            }

            // NAT64 well-known prefix 64:ff9b::/96 (RFC 6052)
            if (b0 == 0x00 && b1 == 0x64 && b2 == 0xFF && b3 == 0x9B &&
                isZeroRange(b, 4, 12)
            ) {
                return isDisallowedIpv4Bytes(b.copyOfRange(12, 16))
            }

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

        private fun isZeroRange(bytes: ByteArray, start: Int, endExclusive: Int): Boolean {
            for (i in start until endExclusive) {
                if (bytes[i].toInt() != 0) return false
            }
            return true
        }

        private fun isIpv4MappedPrefix(bytes: ByteArray): Boolean = bytes.size == 16 &&
            isZeroRange(bytes, 0, 10) &&
            (bytes[10].toInt() and 0xFF) == 0xFF &&
            (bytes[11].toInt() and 0xFF) == 0xFF

        internal fun isIpv4MappedIpv6Literal(host: String): Boolean {
            val h = host.trim().removeSurrounding("[", "]")
            val bytes = parseIpv6LiteralBytes(h) ?: return false
            return isIpv4MappedPrefix(bytes)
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
                // Parse IPv6 literal bytes directly to guarantee zero DNS lookups.
                val bytes = parseIpv6LiteralBytes(cleanHost) ?: return null
                return runCatching { InetAddress.getByAddress(cleanHost, bytes) }.getOrNull()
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

        internal fun parseIpv6LiteralBytes(input: String): ByteArray? {
            if (input.isEmpty() || ':' !in input || '%' in input) return null
            val doubleColonIdx = input.indexOf("::")
            if (doubleColonIdx >= 0 && input.indexOf("::", doubleColonIdx + 2) >= 0) {
                return null
            }

            val leftPart = if (doubleColonIdx >= 0) input.substring(0, doubleColonIdx) else input
            val rightPart = if (doubleColonIdx >= 0) input.substring(doubleColonIdx + 2) else ""

            if (leftPart.startsWith(":") || leftPart.endsWith(":")) return null
            if (rightPart.startsWith(":") || rightPart.endsWith(":")) return null

            val leftTokens = if (leftPart.isEmpty()) emptyList() else leftPart.split(':')
            val rightTokens = if (rightPart.isEmpty()) emptyList() else rightPart.split(':')

            val leftWords = parseIpv6Tokens(leftTokens, allowTrailingIpv4 = doubleColonIdx < 0) ?: return null
            val rightWords = parseIpv6Tokens(rightTokens, allowTrailingIpv4 = doubleColonIdx >= 0) ?: return null

            val totalWords = leftWords.size + rightWords.size
            if (doubleColonIdx < 0) {
                if (totalWords != 8) return null
            } else {
                if (totalWords >= 8) return null
            }

            val out = ByteArray(16)
            var pos = 0
            for (w in leftWords) {
                out[pos++] = ((w ushr 8) and 0xFF).toByte()
                out[pos++] = (w and 0xFF).toByte()
            }
            val missingWords = 8 - totalWords
            pos += missingWords * 2
            for (w in rightWords) {
                out[pos++] = ((w ushr 8) and 0xFF).toByte()
                out[pos++] = (w and 0xFF).toByte()
            }
            return out
        }

        private fun parseIpv6Tokens(tokens: List<String>, allowTrailingIpv4: Boolean): List<Int>? {
            val words = ArrayList<Int>(tokens.size + 1)
            for (i in tokens.indices) {
                val token = tokens[i]
                if (token.isEmpty()) return null
                if (token.contains('.')) {
                    if (!allowTrailingIpv4 || i != tokens.lastIndex) return null
                    val parts = token.split('.')
                    if (parts.size != 4) return null
                    val octets = IntArray(4)
                    for (j in 0 until 4) {
                        val p = parts[j]
                        if (p.isEmpty() || !p.all(Char::isDigit)) return null
                        if (p.length > 1 && p.startsWith('0')) return null
                        val octet = p.toIntOrNull() ?: return null
                        if (octet !in 0..255) return null
                        octets[j] = octet
                    }
                    words.add((octets[0] shl 8) or octets[1])
                    words.add((octets[2] shl 8) or octets[3])
                } else {
                    if (token.length > 4 || !token.all(::isHexDigit)) return null
                    val value = token.toIntOrNull(16) ?: return null
                    words.add(value)
                }
            }
            return words
        }

        private fun isHexDigit(ch: Char): Boolean = ch in '0'..'9' || ch in 'a'..'f' || ch in 'A'..'F'
    }
}
