package app.linkpoint.core.audio

import java.net.InetAddress
import java.net.URI

/**
 * Pure-Kotlin resolver for Second Life parcel music & media URLs.
 *
 * Second Life clubs, DJs, and regions frequently point parcel music URLs at `.pls`, `.m3u`,
 * `.xspf` radio playlists, or bare SHOUTcast v1/v2 endpoints (which require `/;` when the path
 * is empty). Android's legacy `MediaPlayer` rejects all of these; resolving playlists before
 * handing the direct stream URL to Media3/ExoPlayer makes SHOUTcast, Icecast, MP3, AAC+, Ogg,
 * and HLS streams play reliably.
 */
data class ResolvedStream(
    val streamUrl: String,
    val isHls: Boolean = false,
    val fallbackUrls: List<String> = emptyList(),
    val playlistTitle: String? = null,
)

object StreamUrlResolver {
    private val xspfLocationRegex = Regex("""<location>\s*([^<\s][^<]*)\s*</location>""", RegexOption.IGNORE_CASE)
    private val xspfTitleRegex = Regex("""<title>\s*([^<]+)\s*</title>""", RegexOption.IGNORE_CASE)

    private sealed class IpLiteralParseResult {
        data object NotAnIpLiteral : IpLiteralParseResult()
        data object Invalid : IpLiteralParseResult()
        data class Valid(val address: InetAddress) : IpLiteralParseResult()
    }

    /**
     * Returns true if [url] is an HTTP(S) stream URL safe to fetch/play.
     *
     * Performs purely syntactic and IP-literal checks (no blocking DNS lookups) so UI composables
     * can invoke it synchronously. Full DNS resolution checks are enforced by the OkHttp `Dns`
     * implementation on background I/O threads.
     */
    fun isPlayableHttpUrl(url: String): Boolean {
        val trimmed = url.trim()
        if (trimmed.isEmpty()) return false
        return runCatching {
            val uri = URI(trimmed)
            val scheme = uri.scheme?.lowercase()
            if (scheme != "http" && scheme != "https") return@runCatching false
            if (uri.rawUserInfo != null || uri.userInfo != null) return@runCatching false
            val rawHost = uri.host?.trim()
            if (rawHost.isNullOrEmpty()) return@runCatching false
            if (isDisallowedHostname(rawHost)) return@runCatching false
            when (val parsedIp = parseIpLiteral(rawHost)) {
                is IpLiteralParseResult.Valid -> isPublicAddress(parsedIp.address)
                IpLiteralParseResult.Invalid -> false
                IpLiteralParseResult.NotAnIpLiteral -> true
            }
        }.getOrDefault(false)
    }

    /** Returns true if [hostname] targets a local-only name such as `localhost` or `*.local`. */
    fun isDisallowedHostname(hostname: String): Boolean {
        val normalized = hostname.trim()
            .removePrefix("[")
            .removeSuffix("]")
            .trimEnd('.')
            .lowercase()
        if (normalized.isEmpty()) return true
        return normalized == "localhost" ||
            normalized.endsWith(".localhost") ||
            normalized == "local" ||
            normalized.endsWith(".local")
    }

    /**
     * Returns true only when [address] is a globally routable public IP address.
     *
     * Rejects loopback, link-local, site-local (RFC 1918 / deprecated IPv6 site-local),
     * unspecified/any-local (`0.0.0.0/8`, `::`), multicast, IPv6 unique-local (`fc00::/7`),
     * IPv4 CGNAT (`100.64.0.0/10`), IPv4 reserved/broadcast (`240.0.0.0/4`), and IPv6
     * addresses carrying embedded non-public IPv4 addresses (IPv4-mapped `::ffff:0:0/96`,
     * IPv4-translated `::ffff:0:0:0/96`, IPv4-compatible `::/96`, and NAT64 `64:ff9b::/96`).
     */
    fun isPublicAddress(address: InetAddress): Boolean {
        if (address.isLoopbackAddress ||
            address.isLinkLocalAddress ||
            address.isSiteLocalAddress ||
            address.isAnyLocalAddress ||
            address.isMulticastAddress
        ) {
            return false
        }
        val bytes = address.address
        return when (bytes.size) {
            4 -> isPublicIpv4Bytes(bytes)
            16 -> isPublicIpv6Bytes(bytes)
            else -> false
        }
    }

    private fun isPublicIpv4Bytes(bytes: ByteArray): Boolean {
        val b0 = bytes[0].toInt() and 0xFF
        val b1 = bytes[1].toInt() and 0xFF
        // 0.0.0.0/8 ("this network")
        if (b0 == 0) return false
        // 10.0.0.0/8 (RFC 1918)
        if (b0 == 10) return false
        // 100.64.0.0/10 (RFC 6598 CGNAT)
        if (b0 == 100 && (b1 and 0xC0) == 64) return false
        // 127.0.0.0/8 (loopback)
        if (b0 == 127) return false
        // 169.254.0.0/16 (link-local)
        if (b0 == 169 && b1 == 254) return false
        // 172.16.0.0/12 (RFC 1918)
        if (b0 == 172 && (b1 and 0xF0) == 16) return false
        // 192.168.0.0/16 (RFC 1918)
        if (b0 == 192 && b1 == 168) return false
        // 224.0.0.0/4 (multicast) and 240.0.0.0/4 (reserved / broadcast)
        if (b0 >= 224) return false
        return true
    }

    private fun isPublicIpv6Bytes(bytes: ByteArray): Boolean {
        val b0 = bytes[0].toInt() and 0xFF
        val b1 = bytes[1].toInt() and 0xFF
        // fc00::/7 (unique-local)
        if ((b0 and 0xFE) == 0xFC) return false
        // fe80::/10 (link-local)
        if (b0 == 0xFE && (b1 and 0xC0) == 0x80) return false
        // ff00::/8 (multicast)
        if (b0 == 0xFF) return false

        // IPv4-mapped (::ffff:0:0/96)
        if (isZeroRange(bytes, 0, 10) &&
            (bytes[10].toInt() and 0xFF) == 0xFF &&
            (bytes[11].toInt() and 0xFF) == 0xFF
        ) {
            return isPublicIpv4Bytes(bytes.copyOfRange(12, 16))
        }
        // IPv4-translated (::ffff:0:0:0/96)
        if (isZeroRange(bytes, 0, 8) &&
            (bytes[8].toInt() and 0xFF) == 0xFF &&
            (bytes[9].toInt() and 0xFF) == 0xFF &&
            bytes[10].toInt() == 0 &&
            bytes[11].toInt() == 0
        ) {
            return isPublicIpv4Bytes(bytes.copyOfRange(12, 16))
        }
        // IPv4-compatible (::/96, excluding :: and ::1 already caught above)
        if (isZeroRange(bytes, 0, 12)) {
            return isPublicIpv4Bytes(bytes.copyOfRange(12, 16))
        }
        // NAT64 well-known prefix (64:ff9b::/96)
        if (bytes[0].toInt() == 0x00 &&
            (bytes[1].toInt() and 0xFF) == 0x64 &&
            (bytes[2].toInt() and 0xFF) == 0xFF &&
            (bytes[3].toInt() and 0xFF) == 0x9B &&
            isZeroRange(bytes, 4, 12)
        ) {
            return isPublicIpv4Bytes(bytes.copyOfRange(12, 16))
        }
        return true
    }

    private fun isZeroRange(bytes: ByteArray, start: Int, endExclusive: Int): Boolean {
        for (i in start until endExclusive) {
            if (bytes[i].toInt() != 0) return false
        }
        return true
    }

    private fun parseIpLiteral(rawHost: String): IpLiteralParseResult {
        val host = rawHost.trim()
        if (host.startsWith("[") || host.endsWith("]") || host.contains(':')) {
            if (!host.startsWith("[") && host.endsWith("]")) return IpLiteralParseResult.Invalid
            if (host.startsWith("[") && !host.endsWith("]")) return IpLiteralParseResult.Invalid
            val inner = host.removePrefix("[").removeSuffix("]")
            if (inner.isEmpty() || inner.contains('%')) return IpLiteralParseResult.Invalid
            val bytes = parseIpv6Bytes(inner) ?: return IpLiteralParseResult.Invalid
            val addr = runCatching { InetAddress.getByAddress(bytes) }.getOrNull()
                ?: return IpLiteralParseResult.Invalid
            return IpLiteralParseResult.Valid(addr)
        }

        val stripped = host.trimEnd('.')
        if (stripped.isEmpty()) return IpLiteralParseResult.Invalid
        val labels = stripped.split('.')
        val looksLikeIpv4 = labels.all { looksLikeIpv4Part(it) } || labels.last().all { it.isDigit() }
        if (!looksLikeIpv4) return IpLiteralParseResult.NotAnIpLiteral

        val ipv4Bytes = parseIpv4Bytes(labels) ?: return IpLiteralParseResult.Invalid
        val addr = runCatching { InetAddress.getByAddress(ipv4Bytes) }.getOrNull()
            ?: return IpLiteralParseResult.Invalid
        return IpLiteralParseResult.Valid(addr)
    }

    private fun looksLikeIpv4Part(part: String): Boolean {
        if (part.isEmpty()) return false
        if (part.startsWith("0x", ignoreCase = true)) {
            return part.length > 2 && part.substring(2).all { it.isHexDigit() }
        }
        return part.all { it.isDigit() }
    }

    private fun parseIpv4Part(part: String): Long? {
        if (part.isEmpty()) return null
        return when {
            part.startsWith("0x", ignoreCase = true) -> {
                val hex = part.substring(2)
                if (hex.isEmpty() || hex.length > 8) null else hex.toLongOrNull(16)
            }
            part.length > 1 && part.startsWith("0") -> {
                if (part.any { it !in '0'..'7' }) null else part.toLongOrNull(8)
            }
            else -> part.toLongOrNull(10)
        }
    }

    private fun parseIpv4Bytes(labels: List<String>): ByteArray? {
        if (labels.isEmpty() || labels.size > 4) return null
        val values = LongArray(labels.size)
        for (i in labels.indices) {
            val v = parseIpv4Part(labels[i]) ?: return null
            if (v < 0L) return null
            values[i] = v
        }
        val packed: Long = when (values.size) {
            1 -> {
                if (values[0] > 0xFFFF_FFFFL) return null
                values[0]
            }
            2 -> {
                if (values[0] > 0xFFL || values[1] > 0xFF_FFFFL) return null
                (values[0] shl 24) or values[1]
            }
            3 -> {
                if (values[0] > 0xFFL || values[1] > 0xFFL || values[2] > 0xFFFFL) return null
                (values[0] shl 24) or (values[1] shl 16) or values[2]
            }
            4 -> {
                if (values[0] > 0xFFL || values[1] > 0xFFL || values[2] > 0xFFL || values[3] > 0xFFL) return null
                (values[0] shl 24) or (values[1] shl 16) or (values[2] shl 8) or values[3]
            }
            else -> return null
        }
        return byteArrayOf(
            ((packed ushr 24) and 0xFFL).toByte(),
            ((packed ushr 16) and 0xFFL).toByte(),
            ((packed ushr 8) and 0xFFL).toByte(),
            (packed and 0xFFL).toByte(),
        )
    }

    private fun parseIpv6Bytes(input: String): ByteArray? {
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
                if (parts.size != 4 || parts.any { it.isEmpty() || !it.all(Char::isDigit) }) return null
                val v4 = parseIpv4Bytes(parts) ?: return null
                val hi = ((v4[0].toInt() and 0xFF) shl 8) or (v4[1].toInt() and 0xFF)
                val lo = ((v4[2].toInt() and 0xFF) shl 8) or (v4[3].toInt() and 0xFF)
                words.add(hi)
                words.add(lo)
            } else {
                if (token.length > 4 || !token.all { it.isHexDigit() }) return null
                val value = token.toIntOrNull(16) ?: return null
                words.add(value)
            }
        }
        return words
    }

    private fun Char.isHexDigit(): Boolean =
        this in '0'..'9' || this in 'a'..'f' || this in 'A'..'F'

    /** True if the URL path clearly looks like a playlist file that should be fetched & unpacked. */
    fun looksLikePlaylistUrl(url: String): Boolean {
        val path = runCatching { URI(url.trim()).path?.lowercase() }.getOrNull().orEmpty()
        return path.endsWith(".pls") ||
            path.endsWith(".m3u") ||
            path.endsWith(".m3u8") ||
            path.endsWith(".xspf") ||
            path.endsWith(".ram")
    }

    /** True if the URL or content-type indicates an HLS manifest (handled natively by Media3 HLS). */
    fun isHlsUrl(url: String): Boolean {
        val path = runCatching { URI(url.trim()).path?.lowercase() }.getOrNull().orEmpty()
        return path.endsWith(".m3u8")
    }

    /** True if a raw playlist body is an HLS manifest rather than a regular M3U radio playlist. */
    fun isHlsManifestBody(body: String): Boolean {
        return body.contains("#EXT-X-STREAM-INF", ignoreCase = true) ||
            body.contains("#EXT-X-TARGETDURATION", ignoreCase = true) ||
            body.contains("#EXT-X-MEDIA-SEQUENCE", ignoreCase = true)
    }

    /** Parse a `.pls` (SHOUTcast/Icecast INI) playlist body into ordered stream URLs + optional title. */
    fun parsePls(body: String, baseUrl: String): ResolvedStream? {
        val urls = ArrayList<String>()
        var title: String? = null
        for (rawLine in body.lineSequence()) {
            val line = rawLine.trim()
            if (line.isEmpty() || line.startsWith("[") || line.startsWith("#") || line.startsWith(";")) continue
            val eq = line.indexOf('=')
            if (eq <= 0) continue
            val key = line.substring(0, eq).trim().lowercase()
            val value = line.substring(eq + 1).trim()
            if (key.startsWith("file") && value.isNotEmpty()) {
                resolveRelative(baseUrl, value)?.let { urls += it }
            } else if (key == "title1" && value.isNotEmpty() && title == null) {
                title = value
            }
        }
        val first = urls.firstOrNull() ?: return null
        return ResolvedStream(
            streamUrl = first,
            isHls = isHlsUrl(first),
            fallbackUrls = urls.drop(1),
            playlistTitle = title,
        )
    }

    /** Parse an `.m3u` / non-HLS `.m3u8` playlist body into ordered stream URLs + optional title. */
    fun parseM3u(body: String, baseUrl: String): ResolvedStream? {
        if (isHlsManifestBody(body)) {
            val cleanBase = baseUrl.trim()
            return if (isPlayableHttpUrl(cleanBase)) ResolvedStream(streamUrl = cleanBase, isHls = true) else null
        }
        val urls = ArrayList<String>()
        var title: String? = null
        for (rawLine in body.lineSequence()) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue
            if (line.startsWith("#EXTINF:", ignoreCase = true)) {
                val comma = line.indexOf(',')
                if (comma >= 0 && title == null) {
                    title = line.substring(comma + 1).trim().takeIf { it.isNotEmpty() }
                }
                continue
            }
            if (line.startsWith("#")) continue
            resolveRelative(baseUrl, line)?.let { urls += it }
        }
        val first = urls.firstOrNull() ?: return null
        return ResolvedStream(
            streamUrl = first,
            isHls = isHlsUrl(first),
            fallbackUrls = urls.drop(1),
            playlistTitle = title,
        )
    }

    /** Parse an `.xspf` XML playlist body. */
    fun parseXspf(body: String, baseUrl: String): ResolvedStream? {
        val urls = xspfLocationRegex.findAll(body)
            .mapNotNull { resolveRelative(baseUrl, it.groupValues[1].trim()) }
            .toList()
        val first = urls.firstOrNull() ?: return null
        val title = xspfTitleRegex.find(body)?.groupValues?.get(1)?.trim()
        return ResolvedStream(
            streamUrl = first,
            isHls = isHlsUrl(first),
            fallbackUrls = urls.drop(1),
            playlistTitle = title,
        )
    }

    /** Auto-detect playlist format from content-type, URL, or body text. */
    fun parsePlaylistBody(body: String, sourceUrl: String, contentType: String? = null): ResolvedStream? {
        val ct = contentType?.lowercase().orEmpty()
        val path = runCatching { URI(sourceUrl.trim()).path?.lowercase() }.getOrNull().orEmpty()
        return when {
            ct.contains("mpegurl") || isHlsManifestBody(body) || path.endsWith(".m3u") || path.endsWith(".m3u8") ->
                parseM3u(body, sourceUrl)
            ct.contains("scpls") || path.endsWith(".pls") || body.contains("[playlist]", ignoreCase = true) ->
                parsePls(body, sourceUrl)
            ct.contains("xspf") || path.endsWith(".xspf") || body.contains("<playlist", ignoreCase = true) ->
                parseXspf(body, sourceUrl)
            else -> null
        }
    }

    /**
     * Build ordered candidate URLs for a direct stream. For bare SHOUTcast v1 host:port URLs
     * (no path or `/`), appends `/;` as a fallback because SHOUTcast v1 returns HTML status pages
     * to HTTP clients unless `/;` or a non-Mozilla User-Agent is sent.
     */
    fun buildCandidates(rawUrl: String): ResolvedStream {
        val trimmed = rawUrl.trim()
        val fallbacks = ArrayList<String>()
        val _ = runCatching {
            val uri = URI(trimmed)
            val path = uri.path.orEmpty()
            if ((path.isEmpty() || path == "/") && !trimmed.endsWith(";")) {
                val shoutcastUrl = if (trimmed.endsWith("/")) "${trimmed};" else "$trimmed/;"
                fallbacks += shoutcastUrl
            }
        }
        return ResolvedStream(
            streamUrl = trimmed,
            isHls = isHlsUrl(trimmed),
            fallbackUrls = fallbacks,
        )
    }

    /** True for HTTP client/policy error codes where retrying the same URL will never succeed (e.g., 404 Not Found). */
    fun isPermanentHttpFailure(statusCode: Int): Boolean =
        statusCode == 400 || statusCode == 401 || statusCode == 403 ||
            statusCode == 404 || statusCode == 410 || statusCode == 451

    /** True if the HTTP Content-Type header indicates an unpacked playlist manifest rather than raw audio/video. */
    fun looksLikePlaylistContentType(contentType: String?): Boolean {
        val ct = contentType?.lowercase().orEmpty()
        return ct.contains("mpegurl") ||
            ct.contains("scpls") ||
            ct.contains("x-pls") ||
            ct.contains("xspf") ||
            ct.contains("audio/x-mpegurl") ||
            ct.contains("application/pls")
    }

    /** True if an HTTP endpoint returned an HTML status/error page instead of an audio stream. */
    fun isHtmlContentType(contentType: String?): Boolean =
        contentType?.lowercase()?.contains("text/html") == true

    private fun resolveRelative(baseUrl: String, entry: String): String? {
        val clean = entry.trim()
        if (clean.isEmpty()) return null
        return runCatching {
            val resolved = URI(baseUrl.trim()).resolve(clean).toString()
            if (isPlayableHttpUrl(resolved)) resolved else null
        }.getOrNull()
    }
}
