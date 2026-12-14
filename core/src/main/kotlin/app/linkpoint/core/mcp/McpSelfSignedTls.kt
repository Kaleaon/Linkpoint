package app.linkpoint.core.mcp

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.math.BigInteger
import java.net.InetAddress
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.ECGenParameterSpec
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLServerSocket

/**
 * Ephemeral self-signed X.509 v3 TLS server identity for non-loopback [McpLocalServer] listeners.
 *
 * Uses only standard Java / Android API 26+ `java.security` and `javax.net.ssl` APIs (no external
 * crypto dependencies). Generates an ECDSA P-256 (`secp256r1`) key pair and certificate containing
 * a `SubjectAlternativeName` for the bound IP address, plus a colon-separated SHA-256 fingerprint
 * surfaced in the UI for client pinning.
 */
internal class McpTlsServerIdentity(
    val certificate: X509Certificate,
    val sslContext: SSLContext,
    val sha256Fingerprint: String,
) {
    fun createServerSocket(port: Int, backlog: Int, bindAddress: InetAddress): SSLServerSocket {
        val ss = sslContext.serverSocketFactory.createServerSocket(port, backlog, bindAddress) as SSLServerSocket
        val allowedProtocols = ss.supportedProtocols.filter { it == "TLSv1.3" || it == "TLSv1.2" }
        if (allowedProtocols.isNotEmpty()) {
            ss.enabledProtocols = allowedProtocols.toTypedArray()
        }
        return ss
    }
}

internal object McpSelfSignedTls {
    private val OID_ECDSA_WITH_SHA256 = intArrayOf(1, 2, 840, 10045, 4, 3, 2)
    private val OID_COMMON_NAME = intArrayOf(2, 5, 4, 3)
    private val OID_KEY_USAGE = intArrayOf(2, 5, 29, 15)
    private val OID_SUBJECT_ALT_NAME = intArrayOf(2, 5, 29, 17)
    private val OID_BASIC_CONSTRAINTS = intArrayOf(2, 5, 29, 19)
    private val OID_EXT_KEY_USAGE = intArrayOf(2, 5, 29, 37)
    private val OID_SERVER_AUTH = intArrayOf(1, 3, 6, 1, 5, 5, 7, 3, 1)

    private val UTC_TIME_FMT = DateTimeFormatter.ofPattern("yyMMddHHmmss'Z'", Locale.US)
        .withZone(ZoneOffset.UTC)
    private val GEN_TIME_FMT = DateTimeFormatter.ofPattern("yyyyMMddHHmmss'Z'", Locale.US)
        .withZone(ZoneOffset.UTC)

    fun create(bindAddress: InetAddress, commonName: String = "Linkpoint MCP"): McpTlsServerIdentity {
        val random = SecureRandom()
        val kpg = KeyPairGenerator.getInstance("EC")
        kpg.initialize(ECGenParameterSpec("secp256r1"), random)
        val keyPair = kpg.generateKeyPair()

        val now = Instant.now()
        val notBefore = now.minus(5, ChronoUnit.MINUTES)
        val notAfter = now.plus(365, ChronoUnit.DAYS)
        val serial = BigInteger(63, random).abs().max(BigInteger.ONE)

        val sigAlgId = derSequence(derOid(OID_ECDSA_WITH_SHA256))
        val nameDer = derSequence(
            derSet(
                derSequence(
                    derOid(OID_COMMON_NAME),
                    derUtf8String(commonName),
                ),
            ),
        )
        val validityDer = derSequence(derTime(notBefore), derTime(notAfter))
        val extensionsDer = buildExtensions(bindAddress)

        val tbsCert = derSequence(
            derExplicitTag(0, derInteger(BigInteger.valueOf(2))), // v3
            derInteger(serial),
            sigAlgId,
            nameDer,
            validityDer,
            nameDer,
            keyPair.public.encoded, // already DER SubjectPublicKeyInfo
            derExplicitTag(3, extensionsDer),
        )

        val signer = Signature.getInstance("SHA256withECDSA")
        signer.initSign(keyPair.private, random)
        signer.update(tbsCert)
        val sigBytes = signer.sign()

        val certDer = derSequence(
            tbsCert,
            sigAlgId,
            derBitString(sigBytes),
        )

        val cert = CertificateFactory.getInstance("X.509")
            .generateCertificate(ByteArrayInputStream(certDer)) as X509Certificate

        val password = CharArray(0)
        val keyStore = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
            load(null, password)
            setKeyEntry("linkpoint-mcp", keyPair.private, password, arrayOf(cert))
        }
        val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply {
            init(keyStore, password)
        }
        val sslContext = SSLContext.getInstance("TLS").apply {
            init(kmf.keyManagers, null, random)
        }

        return McpTlsServerIdentity(
            certificate = cert,
            sslContext = sslContext,
            sha256Fingerprint = sha256Fingerprint(cert),
        )
    }

    fun sha256Fingerprint(cert: X509Certificate): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(cert.encoded)
        return digest.joinToString(":") { b -> "%02X".format(Locale.US, b.toInt() and 0xFF) }
    }

    private fun buildExtensions(bindAddress: InetAddress): ByteArray {
        val basicConstraints = derExtension(
            oid = OID_BASIC_CONSTRAINTS,
            critical = true,
            value = derSequence(), // CA = FALSE (default)
        )
        // KeyUsage: digitalSignature (bit 0 = 0x80, 7 unused bits)
        val keyUsage = derExtension(
            oid = OID_KEY_USAGE,
            critical = true,
            value = derBitString(byteArrayOf(0x80.toByte()), unusedBits = 7),
        )
        val extKeyUsage = derExtension(
            oid = OID_EXT_KEY_USAGE,
            critical = false,
            value = derSequence(derOid(OID_SERVER_AUTH)),
        )
        val sanEntries = buildList {
            // GeneralName [7] iPAddress (IMPLICIT OCTET STRING)
            add(derTag(0x87, bindAddress.address))
            if (bindAddress.isLoopbackAddress) {
                // GeneralName [2] dNSName (IMPLICIT IA5String)
                add(derTag(0x82, "localhost".toByteArray(Charsets.US_ASCII)))
            }
        }
        val san = derExtension(
            oid = OID_SUBJECT_ALT_NAME,
            critical = false,
            value = derSequence(*sanEntries.toTypedArray()),
        )
        return derSequence(basicConstraints, keyUsage, extKeyUsage, san)
    }

    private fun derExtension(oid: IntArray, critical: Boolean, value: ByteArray): ByteArray =
        if (critical) {
            derSequence(derOid(oid), derBoolean(true), derOctetString(value))
        } else {
            derSequence(derOid(oid), derOctetString(value))
        }

    private fun derBoolean(value: Boolean): ByteArray =
        byteArrayOf(0x01, 0x01, if (value) 0xFF.toByte() else 0x00)

    private fun derInteger(value: BigInteger): ByteArray =
        derTag(0x02, value.toByteArray())

    private fun derBitString(data: ByteArray, unusedBits: Int = 0): ByteArray {
        val content = ByteArray(data.size + 1)
        content[0] = (unusedBits and 0xFF).toByte()
        System.arraycopy(data, 0, content, 1, data.size)
        return derTag(0x03, content)
    }

    private fun derOctetString(data: ByteArray): ByteArray =
        derTag(0x04, data)

    private fun derUtf8String(text: String): ByteArray =
        derTag(0x0C, text.toByteArray(Charsets.UTF_8))

    private fun derTime(instant: Instant): ByteArray {
        val year = instant.atZone(ZoneOffset.UTC).year
        return if (year in 1950..2049) {
            derTag(0x17, UTC_TIME_FMT.format(instant).toByteArray(Charsets.US_ASCII))
        } else {
            derTag(0x18, GEN_TIME_FMT.format(instant).toByteArray(Charsets.US_ASCII))
        }
    }

    private fun derOid(arcs: IntArray): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(arcs[0] * 40 + arcs[1])
        for (i in 2 until arcs.size) {
            writeBase128(out, arcs[i])
        }
        return derTag(0x06, out.toByteArray())
    }

    private fun writeBase128(out: ByteArrayOutputStream, value: Int) {
        if (value == 0) {
            out.write(0)
            return
        }
        val buf = IntArray(5)
        var n = 0
        var v = value
        while (v > 0) {
            buf[n++] = v and 0x7F
            v = v ushr 7
        }
        for (i in n - 1 downTo 0) {
            val b = if (i > 0) buf[i] or 0x80 else buf[i]
            out.write(b)
        }
    }

    private fun derSequence(vararg elements: ByteArray): ByteArray =
        derConstructed(0x30, elements)

    private fun derSet(vararg elements: ByteArray): ByteArray =
        derConstructed(0x31, elements)

    private fun derExplicitTag(tagNumber: Int, inner: ByteArray): ByteArray =
        derTag(0xA0 or tagNumber, inner)

    private fun derConstructed(tag: Int, elements: Array<out ByteArray>): ByteArray {
        val body = ByteArrayOutputStream()
        for (el in elements) body.write(el)
        return derTag(tag, body.toByteArray())
    }

    private fun derTag(tag: Int, content: ByteArray): ByteArray {
        val out = ByteArrayOutputStream(content.size + 6)
        out.write(tag)
        writeLength(out, content.size)
        out.write(content)
        return out.toByteArray()
    }

    private fun writeLength(out: ByteArrayOutputStream, length: Int) {
        if (length < 0x80) {
            out.write(length)
            return
        }
        var n = 0
        var temp = length
        val bytes = ByteArray(4)
        while (temp > 0) {
            bytes[n++] = (temp and 0xFF).toByte()
            temp = temp ushr 8
        }
        out.write(0x80 or n)
        for (i in n - 1 downTo 0) {
            out.write(bytes[i].toInt() and 0xFF)
        }
    }
}
