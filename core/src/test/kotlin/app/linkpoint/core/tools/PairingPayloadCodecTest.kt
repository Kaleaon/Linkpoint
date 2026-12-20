package app.linkpoint.core.tools

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PairingPayloadCodecTest {
    @Test
    fun `round-trips secondlife and hop SLURLs`() {
        val encodedSl = PairingPayloadCodec.encodeSlurl("Ahern Plaza", 128, 64, 30)
        assertEquals("secondlife://Ahern%20Plaza/128/64/30", encodedSl)

        val parsedSl = PairingPayloadCodec.parse(encodedSl!!) as? PairingPayload.Slurl
        assertNotNull(parsedSl)
        assertFalse(parsedSl!!.containsSecrets)
        assertEquals("Ahern Plaza", parsedSl.destination?.region)
        assertEquals(128, parsedSl.destination?.x)
        assertEquals(64, parsedSl.destination?.y)
        assertEquals(30, parsedSl.destination?.z)

        val encodedHop = PairingPayloadCodec.encodeSlurl("Sandbox", 10, 20, 40, gridHost = "hg.osgrid.org:80")
        assertEquals("hop://hg.osgrid.org:80/Sandbox/10/20/40", encodedHop)
        val parsedHop = PairingPayloadCodec.parse(encodedHop!!) as? PairingPayload.Slurl
        assertNotNull(parsedHop)
        assertEquals("Sandbox", parsedHop!!.destination?.region)
        assertEquals("hg.osgrid.org:80", parsedHop.destination?.gridHost)
    }

    @Test
    fun `parses web map SLURLs and rejects arbitrary web URLs`() {
        val webSlurl = PairingPayloadCodec.parse("https://maps.secondlife.com/secondlife/Help%20Island/128/128/25")
        assertTrue(webSlurl is PairingPayload.Slurl)
        assertEquals("Help Island", (webSlurl as PairingPayload.Slurl).destination?.region)

        assertNull(PairingPayloadCodec.parse("https://example.com/not-a-slurl"))
        assertNull(PairingPayloadCodec.parse("http://192.168.1.42:9000/"))
        assertNull(PairingPayloadCodec.parse("not a valid payload"))
    }

    @Test
    fun `round-trips RFC 1918 LAN Local Region invite`() {
        val encoded =
            PairingPayloadCodec.encodeLocalRegion(
                loginUrl = "http://192.168.1.42:9000/",
                inviteCode = "48291037",
                label = "Living Room Sim",
            )
        assertNotNull(encoded)
        assertTrue(encoded!!.startsWith("linkpoint://pair/local-region?"))

        val parsed = PairingPayloadCodec.parse(encoded) as? PairingPayload.LocalRegion
        assertNotNull(parsed)
        assertTrue(parsed!!.containsSecrets)
        assertEquals("http://192.168.1.42:9000/", parsed.loginUrl)
        assertEquals("48291037", parsed.inviteCode)
        assertEquals("Living Room Sim", parsed.label)
    }

    @Test
    fun `accepts all RFC 1918 private LAN ranges and rejects loopback and public hosts`() {
        assertTrue(PairingPayloadCodec.isPrivateLanHost("10.0.0.1"))
        assertTrue(PairingPayloadCodec.isPrivateLanHost("172.16.0.1"))
        assertTrue(PairingPayloadCodec.isPrivateLanHost("172.31.255.254"))
        assertTrue(PairingPayloadCodec.isPrivateLanHost("192.168.0.1"))

        assertFalse(PairingPayloadCodec.isPrivateLanHost("127.0.0.1"))
        assertFalse(PairingPayloadCodec.isPrivateLanHost("localhost"))
        assertFalse(PairingPayloadCodec.isPrivateLanHost("172.15.0.1"))
        assertFalse(PairingPayloadCodec.isPrivateLanHost("172.32.0.1"))
        assertFalse(PairingPayloadCodec.isPrivateLanHost("169.254.1.1"))
        assertFalse(PairingPayloadCodec.isPrivateLanHost("8.8.8.8"))
        assertFalse(PairingPayloadCodec.isPrivateLanHost("grid.example.org"))

        // Encoding and parsing both reject loopback and public hosts
        assertNull(PairingPayloadCodec.encodeLocalRegion("http://127.0.0.1:9000/", "48291037"))
        assertNull(PairingPayloadCodec.encodeLocalRegion("http://8.8.8.8:9000/", "48291037"))
        assertNull(
            PairingPayloadCodec.parse(
                "linkpoint://pair/local-region?loginUrl=http%3A%2F%2F127.0.0.1%3A9000%2F&inviteCode=48291037",
            ),
        )
        assertNull(
            PairingPayloadCodec.parse(
                "linkpoint://pair/local-region?loginUrl=http%3A%2F%2F198.51.100.10%3A9000%2F&inviteCode=48291037",
            ),
        )
        assertNull(
            PairingPayloadCodec.parse(
                "linkpoint://pair/local-region?loginUrl=http%3A%2F%2F192.168.1.42%3A9000%2F",
            ),
        )
    }

    @Test
    fun `defaults MCP QR payload to endpoint and TLS only without secrets`() {
        val defaultEncoded =
            PairingPayloadCodec.encodeMcp(
                endpointUrl = "https://192.168.1.42:8443/mcp",
                transport = McpTransport.STREAMABLE_HTTP,
                tlsFingerprintSha256 = "9F:4A:2C:8E:1B:7D:3A:0F",
                bearerToken = "super-secret-bearer-token",
                relayToken = "super-secret-relay-token",
            )
        assertNotNull(defaultEncoded)
        assertFalse(defaultEncoded!!.contains("super-secret-bearer-token"))
        assertFalse(defaultEncoded.contains("super-secret-relay-token"))

        val parsedDefault = PairingPayloadCodec.parse(defaultEncoded) as? PairingPayload.McpClient
        assertNotNull(parsedDefault)
        assertFalse(parsedDefault!!.containsSecrets)
        assertEquals("https://192.168.1.42:8443/mcp", parsedDefault.endpointUrl)
        assertEquals(McpTransport.STREAMABLE_HTTP, parsedDefault.transport)
        assertEquals("9F:4A:2C:8E:1B:7D:3A:0F", parsedDefault.tlsFingerprintSha256)
        assertNull(parsedDefault.bearerToken)
        assertNull(parsedDefault.relayToken)
    }

    @Test
    fun `round-trips MCP QR payload with opt-in secret tokens`() {
        val secretEncoded =
            PairingPayloadCodec.encodeMcp(
                endpointUrl = "wss://relay.example.org/mcp",
                transport = McpTransport.WEBSOCKET_RELAY,
                bearerToken = "bearer-abc-123",
                relayToken = "relay-xyz-789",
                includeSecrets = true,
            )
        assertNotNull(secretEncoded)

        val parsed = PairingPayloadCodec.parse(secretEncoded!!) as? PairingPayload.McpClient
        assertNotNull(parsed)
        assertTrue(parsed!!.containsSecrets)
        assertEquals("wss://relay.example.org/mcp", parsed.endpointUrl)
        assertEquals(McpTransport.WEBSOCKET_RELAY, parsed.transport)
        assertEquals("bearer-abc-123", parsed.bearerToken)
        assertEquals("relay-xyz-789", parsed.relayToken)
    }

    @Test
    fun `rejects malformed MCP and linkpoint pairing payloads`() {
        assertNull(PairingPayloadCodec.encodeMcp("ws://insecure.example.org/mcp", McpTransport.WEBSOCKET_RELAY))
        assertNull(PairingPayloadCodec.encodeMcp("https://192.168.1.42:8443/mcp", tlsFingerprintSha256 = "not-hex!"))
        assertNull(PairingPayloadCodec.parse("linkpoint://pair/unknown?foo=bar"))
        assertNull(PairingPayloadCodec.parse("linkpoint://pair/mcp?url=ftp%3A%2F%2F192.168.1.42%2Fmcp"))
    }

    @Test
    fun `round-trips routine trigger URI with strict identifier validation`() {
        val encoded = PairingPayloadCodec.encodeRoutineTrigger("photo_studio")
        assertEquals("linkpoint://routine/photo_studio", encoded)

        val parsed = PairingPayloadCodec.parse(encoded!!) as? PairingPayload.RoutineTrigger
        assertNotNull(parsed)
        assertEquals("photo_studio", parsed!!.routineId)
        assertFalse(parsed.containsSecrets)

        val customEncoded = PairingPayloadCodec.encodeRoutineTrigger("custom-1234_AB")
        assertEquals("linkpoint://routine/custom-1234_AB", customEncoded)
        assertEquals(
            PairingPayload.RoutineTrigger("custom-1234_AB"),
            PairingPayloadCodec.parse("LINKPOINT://ROUTINE/custom-1234_AB"),
        )
    }

    @Test
    fun `rejects invalid routine trigger identifiers and malformed routine URIs`() {
        assertNull(PairingPayloadCodec.encodeRoutineTrigger(""))
        assertNull(PairingPayloadCodec.encodeRoutineTrigger("   "))
        assertNull(PairingPayloadCodec.encodeRoutineTrigger("-leading-dash"))
        assertNull(PairingPayloadCodec.encodeRoutineTrigger("_leading-underscore"))
        assertNull(PairingPayloadCodec.encodeRoutineTrigger("has space"))
        assertNull(PairingPayloadCodec.encodeRoutineTrigger("../escape"))
        assertNull(PairingPayloadCodec.encodeRoutineTrigger("a/b"))
        assertNull(PairingPayloadCodec.encodeRoutineTrigger("a".repeat(65)))

        assertNull(PairingPayloadCodec.parse("linkpoint://routine/"))
        assertNull(PairingPayloadCodec.parse("linkpoint://routine/photo_studio/extra"))
        assertNull(PairingPayloadCodec.parse("linkpoint://routine/photo_studio?token=abc"))
        assertNull(PairingPayloadCodec.parse("linkpoint://routine/photo_studio#frag"))
        assertNull(PairingPayloadCodec.parse("linkpoint://routine/.."))
        assertNull(PairingPayloadCodec.parse("linkpoint://routine/photo%20studio"))
        assertNull(PairingPayloadCodec.parse("linkpoint://user@routine/photo_studio"))
        assertNull(PairingPayloadCodec.parse("linkpoint://routine:8080/photo_studio"))
    }
}
